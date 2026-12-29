import Foundation

struct SessionInfo: Decodable {
    let id: String
    let csrfToken: String
}

struct LoginSession: Decodable, Identifiable {
    let id, name: String
    let current: Bool
    let lastActiveAt: Int?
}

struct Device: Codable, Identifiable {
    let id, name: String
    let presence, inventoryStatus: String?
    let lastSeenAt, sendCapability, sendCapabilityAt, serverTime: Int?

    var recentlyPolled: Bool {
        guard let serverTime, let sendCapabilityAt else { return false }
        return serverTime - sendCapabilityAt <= 60_000
    }
}

struct RestorableDevice: Decodable, Identifiable {
    let id, name: String
}

struct Invitation: Codable {
    let server, pairingToken: String
    let apiVersion, expiresAt: Int

    var qrData: Data? {
        try? JSONSerialization.data(withJSONObject: [
            "type": "simlink.pairing", "version": 1, "server": server,
            "pairingToken": pairingToken, "apiVersion": apiVersion, "expiresAt": expiresAt
        ])
    }
}

struct SIM: Codable, Identifiable {
    let id, deviceId, simKey, carrier, name, phoneNumber, state: String
    let slotIndex: Int
    let historyTargetId: String?

    var title: String {
        if !name.isEmpty { return name }
        if !phoneNumber.isEmpty { return phoneNumber }
        return (carrier.isEmpty ? "SIM" : carrier) + " · 卡槽 \(slotIndex + 1)"
    }
    var stateText: String {
        switch state {
        case "active": "使用中"
        case "inactive": "历史卡"
        case "detached": "已解绑"
        default: "状态未知"
        }
    }
}

struct RecordKey: Hashable, Codable {
    let deviceId: String
    let simKey: String?
    let legacySubscription: Int?
    let number: String

    init(device: String, sim: String?, subscription: Int? = nil, sender: String) {
        deviceId = device
        simKey = sim
        legacySubscription = sim == nil ? subscription : nil
        number = Phone.international(sender) ?? sender
    }
}

enum Phone {
    static func digits(_ text: String) -> String {
        String(text.filter { !$0.isWhitespace && !"()-".contains($0) })
    }
    static func international(_ text: String) -> String? {
        let value = digits(text)
        guard value.range(of: #"^\+[1-9][0-9]{6,14}$"#, options: .regularExpression) != nil else { return nil }
        return value
    }
    static func dial(_ text: String) -> URL? {
        let value = digits(text)
        guard value.range(of: #"^\+?[0-9]{3,40}$"#, options: .regularExpression) != nil else { return nil }
        return URL(string: "tel:" + value)
    }
}

struct Incoming: Codable, Identifiable {
    let sequence, receivedAt: Int
    let deviceId, sender, body: String
    let simKey: String?
    let subscriptionId: Int?
    var readVersion: Int
    var isRead: Bool

    var id: Int { sequence }
    var key: RecordKey {
        RecordKey(device: deviceId, sim: simKey, subscription: subscriptionId, sender: sender)
    }
}

struct Reading: Codable {
    let sequence, readVersion: Int
    let isRead: Bool
}

struct DraftRequest: Codable, Equatable {
    let requestId, simId, recipient, body: String
    var payload: [String: String] {
        ["requestId": requestId, "simId": simId, "recipient": recipient, "body": body]
    }
}

struct Command: Codable, Identifiable {
    let id, requestId, deviceId, simId, simKey, recipient, body, state: String
    let reason: String?
    let createdAt, expiresAt: Int
    let parts: [Int?]

    var key: RecordKey { RecordKey(device: deviceId, sim: simKey, sender: recipient) }
    var status: String {
        switch state {
        case "pending": "等待手机领取"
        case "claimed": "手机已领取，等待结果"
        case "sent": "已发送 · 暂无送达报告"
        case "unknown": "结果未确认，可能已发出"
        case "partial": "部分分段已发出，请核对"
        case "failed": "发送失败"
        case "rejected": reason == "sim_changed" ? "SIM 已改变，未发送" : "手机拒绝执行，未发送"
        case "cancelled": reason == "expired" ? "等待超时，未发送" : "已取消，未发送"
        case "expired": "等待超时，未发送"
        default: "状态待确认"
        }
    }
}

struct CallRecord: Codable, Identifiable {
    let sequence, startedAt, durationSeconds: Int
    let number, simKey: String?
    let deviceId, outcome: String
    var viewedAt: Int?

    var id: Int { sequence }
    var isMissed: Bool { outcome == "missed" }
    var title: String {
        switch outcome {
        case "incoming": "已接来电"
        case "missed": "未接来电"
        case "rejected": "已拒接"
        case "blocked": "已拦截"
        default: "来电"
        }
    }
}

enum Entry: Identifiable {
    case received(Incoming)
    case sent(Command)

    var id: String {
        switch self {
        case .received(let item): "message:\(item.sequence)"
        case .sent(let item): "command:\(item.id)"
        }
    }
    var key: RecordKey {
        switch self {
        case .received(let item): item.key
        case .sent(let item): item.key
        }
    }
    var at: Int {
        switch self {
        case .received(let item): item.receivedAt
        case .sent(let item): item.createdAt
        }
    }
    var body: String {
        switch self {
        case .received(let item): item.body
        case .sent(let item): item.body
        }
    }
}

struct ThreadSummary: Identifiable {
    let id: RecordKey
    let timeline: [Entry]
    var last: Entry { timeline[timeline.count - 1] }
    var messages: [Incoming] {
        timeline.compactMap { if case .received(let item) = $0 { return item }; return nil }
    }
    var unread: [Incoming] { messages.filter { !$0.isRead } }

    static func collect(messages: [Incoming], commands: [Command]) -> [ThreadSummary] {
        let events = messages.map(Entry.received) + commands.map(Entry.sent)
        let groups = Dictionary(grouping: events, by: \.key)
        return groups.map { key, items in
            ThreadSummary(id: key, timeline: items.sorted {
                ($0.at, $0.id) < ($1.at, $1.id)
            })
        }.sorted { ($0.last.at, $0.last.id) > ($1.last.at, $1.last.id) }
    }
}

struct Snapshot: Codable {
    var messages: [Int: Incoming] = [:]
    var commands: [Command] = []
    var devices: [Device] = []
    var sims: [SIM] = []
    var calls: [Int: CallRecord] = [:]
    var lastSync: Date?

    func sim(device: String, key: String?) -> SIM? {
        sims.first { $0.deviceId == device && $0.simKey == key }
    }

    func matches(device: String, key: String?, filter: String?) -> Bool {
        guard let filter else { return true }
        guard let card = sim(device: device, key: key) else { return filter == "history" }
        if filter == "history" { return card.state != "active" && card.historyTargetId == nil }
        return card.id == filter || card.historyTargetId == filter
    }

    func canSend(_ sim: SIM) -> Bool {
        sim.state == "active" && devices.contains { $0.id == sim.deviceId && $0.sendCapability == 1 }
    }

    mutating func apply(_ read: Reading) {
        guard var message = messages[read.sequence], read.readVersion >= message.readVersion else { return }
        message.readVersion = read.readVersion
        message.isRead = read.isRead
        messages[read.sequence] = message
    }

    mutating func merge(_ call: CallRecord) {
        var row = call
        if let previous = calls[row.sequence]?.viewedAt { row.viewedAt = previous }
        calls[row.sequence] = row
    }

    func compacted() -> Snapshot {
        var copy = self
        let after = (messages.keys.max() ?? 0) - 500
        copy.messages = messages.filter { key, _ in key > after }
        let since = (calls.keys.max() ?? 0) - 100
        copy.calls = calls.filter { key, _ in key > since }
        return copy
    }
}

extension Int {
    var timestamp: Date { Date(timeIntervalSince1970: Double(self) / 1000) }
}
