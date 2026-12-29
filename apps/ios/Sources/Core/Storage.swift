import CryptoKit
import Foundation
import Security
import SwiftData

// One active login. Never store passwords, CSRF tokens, push tokens or unsubmitted drafts.
struct Credentials: Codable {
    let origin, cookie, sessionID: String
    let key: Data
    var subscription: String?

    init(origin: String, cookie: String, sessionID: String) {
        self.origin = origin
        self.cookie = cookie
        self.sessionID = sessionID
        key = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
    }
}

enum Keychain {
    private static var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: Bundle.main.bundleIdentifier ?? "dev.simlink.client",
         kSecAttrAccount as String: "active-session"]
    }

    static func load() throws -> Credentials? {
        var params = query
        params[kSecReturnData as String] = true
        var result: CFTypeRef?
        let status = SecItemCopyMatching(params as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data,
              let value = try? JSONDecoder().decode(Credentials.self, from: data)
        else { throw ClientError.storage }
        return value
    }

    static func save(_ session: Credentials) throws {
        let values: [String: Any] = [
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            kSecValueData as String: try JSONEncoder().encode(session)
        ]
        var status = SecItemUpdate(query as CFDictionary, values as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(values) { _, new in new } as CFDictionary, nil)
        }
        if status != errSecSuccess { throw ClientError.storage }
    }

    static func clear() { SecItemDelete(query as CFDictionary) }
}

@Model
final class SavedData {
    @Attribute(.unique) var id: String
    var ciphertext: Data
    init(id: String, ciphertext: Data) {
        self.id = id
        self.ciphertext = ciphertext
    }
}

@MainActor
final class LocalStore {
    private let container: ModelContainer
    private let context: ModelContext
    private let key: SymmetricKey
    private let sessionID: String

    init(_ credentials: Credentials, memoryOnly: Bool = false) throws {
        let options = ModelConfiguration(isStoredInMemoryOnly: memoryOnly, cloudKitDatabase: .none)
        container = try ModelContainer(for: SavedData.self, configurations: options)
        context = ModelContext(container)
        context.autosaveEnabled = false
        key = SymmetricKey(data: credentials.key)
        sessionID = credentials.sessionID
    }

    private func record(_ name: String) throws -> SavedData? {
        let id = sessionID + ":" + name
        let descriptor = FetchDescriptor<SavedData>(predicate: #Predicate { $0.id == id })
        return try context.fetch(descriptor).first
    }

    func read<Value: Decodable>(_ name: String, as: Value.Type) throws -> Value? {
        guard let item = try record(name) else { return nil }
        let box = try AES.GCM.SealedBox(combined: item.ciphertext)
        let bytes = try AES.GCM.open(box, using: key, authenticating: Data(item.id.utf8))
        return try JSONDecoder().decode(Value.self, from: bytes)
    }

    func save<Value: Encodable>(_ value: Value, as name: String) throws {
        let id = sessionID + ":" + name
        let bytes = try JSONEncoder().encode(value)
        guard let sealed = try AES.GCM.seal(bytes, using: key, authenticating: Data(id.utf8)).combined
        else { throw ClientError.storage }
        if let old = try record(name) {
            old.ciphertext = sealed
        } else {
            context.insert(SavedData(id: id, ciphertext: sealed))
        }
        do { try context.save() } catch { context.rollback(); throw error }
    }

    func clear() throws {
        try context.delete(model: SavedData.self)
        try context.save()
    }
}
