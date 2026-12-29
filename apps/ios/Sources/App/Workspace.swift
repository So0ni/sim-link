import Foundation
import Observation
import UIKit
import UserNotifications

struct MessagesPage: Decodable {
    let messages: [Incoming]
    let nextCursor: String
}

private struct ReadingsPage: Decodable {
    let states: [Reading]
    let nextCursor: String
}

private struct ReadResult: Decodable {
    let states: [Reading]
    let conflicts: [Int]
}

private struct CallsPage: Decodable {
    let calls: [CallRecord]
    let nextCursor: String?
}

private struct CommandsPage: Decodable { let commands: [Command] }
private struct DevicesPage: Decodable { let devices: [Device] }
private struct CardsPage: Decodable { let sims: [SIM] }
private struct Outstanding: Codable {
    let request: DraftRequest?
    let reply: RecordKey?
}

@MainActor @Observable
final class Workspace {
    let api: API
    let cache: LocalStore
    private(set) var credentials: Credentials
    private(set) var snapshot: Snapshot
    private(set) var isSyncing = false
    private(set) var isLoadingCalls = false
    private(set) var missedRefresh = false
    private(set) var pending: DraftRequest?
    private(set) var sending = false
    private(set) var before: String?
    private(set) var callsAvailable = true
    var alert: String?
    var drafts: [RecordKey: String] = [:]
    var composeText = ""
    var composeRecipient = ""
    var composeSIM = ""
    var stop: (() -> Void)?

    @ObservationIgnored private var stopped = false
    @ObservationIgnored private var firstCallPage = true
    @ObservationIgnored private var messageCursor = "0"
    @ObservationIgnored private var readingCursor = "0"
    @ObservationIgnored private var waiting: [Int: Reading] = [:]
    @ObservationIgnored private var commandRevision = 0
    @ObservationIgnored private var pendingReply: RecordKey?
    @ObservationIgnored private var hasEnteredForeground = false
    @ObservationIgnored private var registering = false
    @ObservationIgnored private var appliedToken: String?
    @ObservationIgnored private var deferredToken: String?
    @ObservationIgnored private var lastCheck: Date = .distantPast

    init(api: API, credentials: Credentials, cache: LocalStore) throws {
        self.api = api
        self.credentials = credentials
        self.cache = cache
        snapshot = (try? cache.read("recent", as: Snapshot.self)) ?? Snapshot()
        let outstanding = try cache.read("outstanding", as: Outstanding.self)
        pending = outstanding?.request
        pendingReply = outstanding?.reply
    }

    var threads: [ThreadSummary] {
        ThreadSummary.collect(messages: Array(snapshot.messages.values), commands: snapshot.commands)
    }
    var unread: Int { snapshot.messages.values.count { !$0.isRead } }
    var canSend: [SIM] { snapshot.sims.filter { snapshot.canSend($0) } }

    func name(_ card: SIM) -> String {
        let duplicate = snapshot.sims.contains {
            $0.id != card.id && $0.title == card.title && $0.state == "active"
        }
        guard duplicate else { return card.title }
        let device = snapshot.devices.first { $0.id == card.deviceId }?.name ?? "网关"
        return "\(card.title) · \(device) · 卡槽 \(card.slotIndex + 1)"
    }

    func close() {
        guard !stopped else { return }
        stopped = true
        api.stop()
        try? cache.clear()
        Keychain.clear()
        Notifications.shared.signOut()
        stop?()
    }

    func logout() async {
        do {
            try await api.write("/auth/logout")
            close()
        } catch { show(error) }
    }

    func show(_ error: Error) {
        if !stopped && !Task.isCancelled { alert = error.localizedDescription }
    }

    private func checkpoint() {
        guard !stopped else { return }
        do { try cache.save(snapshot.compacted(), as: "recent") }
        catch { alert = "无法保存最近记录，当前页面仍可使用。" }
    }

    private func accept(_ rows: [Incoming]) {
        for item in rows {
            if let existing = snapshot.messages[item.sequence], existing.readVersion > item.readVersion {
                continue
            }
            snapshot.messages[item.sequence] = item
            if let read = waiting.removeValue(forKey: item.sequence) { snapshot.apply(read) }
        }
    }

    private func apply(_ states: [Reading]) {
        for state in states {
            if snapshot.messages[state.sequence] != nil { snapshot.apply(state) }
            else if (waiting[state.sequence]?.readVersion ?? -1) < state.readVersion {
                waiting[state.sequence] = state
            }
        }
    }

    private func syncMessages() async throws -> Bool {
        var changed = false
        for _ in 0..<20 {
            let page: MessagesPage = try await api.request("/messages?after=\(messageCursor)")
            try Task.checkCancellation()
            accept(page.messages)
            messageCursor = page.nextCursor
            changed = changed || !page.messages.isEmpty
            if page.messages.count < 100 { break }
        }
        for _ in 0..<20 {
            let page: ReadingsPage = try await api.request("/messages/reading?after=\(readingCursor)")
            try Task.checkCancellation()
            apply(page.states)
            readingCursor = page.nextCursor
            changed = changed || !page.states.isEmpty
            if page.states.count < 100 { break }
        }
        return changed
    }

    func refresh() async {
        guard !isSyncing, !stopped else { return }
        isSyncing = true
        defer { isSyncing = false }
        do {
            let changed = try await syncMessages()
            let cards: CardsPage = try await api.request("/sims")
            let devices: DevicesPage = try await api.request("/devices")
            let revision = commandRevision
            let commands: CommandsPage = try await api.request("/commands")
            try Task.checkCancellation()
            guard !stopped else { return }
            snapshot.sims = cards.sims
            snapshot.devices = devices.devices
            if revision == commandRevision { snapshot.commands = commands.commands }
            if let pending, let command = snapshot.commands.first(where: { $0.requestId == pending.requestId }) {
                try confirm(command, for: pending)
            }
            do {
                let page: CallsPage = try await api.request("/calls")
                for call in page.calls { snapshot.merge(call) }
                if firstCallPage { before = page.nextCursor; firstCallPage = false }
            } catch let e as ClientError where e.status == 404 {
                callsAvailable = false
            }
            let previous = snapshot.lastSync
            snapshot.lastSync = Date()
            missedRefresh = false
            if changed || previous == nil || Date().timeIntervalSince(lastCheck) > 30 {
                checkpoint()
                lastCheck = Date()
            }
            if let deferredToken, !registering {
                await setRegistration(deferredToken)
            } else if credentials.subscription != nil && !registering {
                await Notifications.shared.reconcile(self)
            }
        } catch {
            if !Task.isCancelled && !stopped { missedRefresh = true }
        }
    }

    func runForeground() async {
        var delay = 5
        if Notifications.configured && credentials.subscription != nil { UIApplication.shared.registerForRemoteNotifications() }
        // Login and restoration already verified this session before mounting the tabs.
        if hasEnteredForeground {
            do {
                let info = try await api.verify()
                if info.id != credentials.sessionID { close(); return }
            } catch { if !Task.isCancelled { missedRefresh = true } }
        }
        hasEnteredForeground = true
        while !Task.isCancelled && !stopped {
            await refresh()
            delay = missedRefresh ? min(delay * 2, 60) : 5
            try? await Task.sleep(for: .seconds(delay))
        }
    }

    func clearRecent() {
        snapshot = Snapshot()
        waiting = [:]
        firstCallPage = true
        before = nil
        messageCursor = "0"
        readingCursor = "0"
        checkpoint()
    }

    func mark(_ rows: [Incoming], read: Bool) async {
        let items = rows.filter { $0.isRead != read }
        guard !items.isEmpty && !stopped else { return }
        do {
            for start in stride(from: 0, to: items.count, by: 100) {
                let portion = items.dropFirst(start).prefix(100)
                let body = portion.map { ["sequence": $0.sequence, "readVersion": $0.readVersion] }
                let result: ReadResult = try await api.request("/messages/reading", method: "PATCH",
                                                                body: ["isRead": read, "messages": body])
                apply(result.states)
                let keys = result.states.compactMap { item in
                    snapshot.messages[item.sequence]?.isRead == true ? "message:\(item.sequence)" : nil
                }
                if !keys.isEmpty {
                    await Notifications.shared.remove(keys, session: credentials.sessionID)
                }
                if !result.conflicts.isEmpty {
                    alert = "其他设备已更新阅读状态，已保留最新结果。"
                    break
                }
            }
            checkpoint()
        } catch { show(error) }
    }

    func loadCallPage() async {
        guard let before, !isLoadingCalls else { return }
        isLoadingCalls = true
        defer { isLoadingCalls = false }
        do {
            let page: CallsPage = try await api.request("/calls?before=\(before)")
            for call in page.calls { snapshot.merge(call) }
            self.before = page.nextCursor
        } catch { show(error) }
    }

    func viewCall(_ id: Int) async {
        guard snapshot.calls[id]?.viewedAt == nil else { return }
        do {
            try await api.write("/calls/\(id)/view")
            snapshot.calls[id]?.viewedAt = Int(Date().timeIntervalSince1970 * 1000)
            await Notifications.shared.remove(["call:\(id)"], session: credentials.sessionID)
            checkpoint()
        } catch { show(error) }
    }

    // Only use trusted event IDs. Neither the target SIM nor the number is taken from push data.
    func resolveMessage(_ sequence: Int) async throws -> Incoming {
        let page: MessagesPage = try await api.request("/messages?after=\(sequence - 1)")
        guard let message = page.messages.first(where: { $0.sequence == sequence }) else {
            throw ClientError.invalidResponse
        }
        accept([message])
        return message
    }

    func resolveCall(_ sequence: Int) async throws {
        let call: CallRecord = try await api.request("/calls/\(sequence)")
        guard call.sequence == sequence else { throw ClientError.invalidResponse }
        snapshot.merge(call)
    }

    func edit(_ path: String, method: String = "PATCH", body: [String: Any]? = nil) async -> Bool {
        do {
            try await api.write(path, method: method, body: body)
            await refresh()
            return true
        } catch { show(error); return false }
    }

    func cancel(_ command: Command) async {
        do {
            let updated: Command = try await api.request("/commands/\(command.id)/cancel", method: "POST")
            commandRevision += 1
            snapshot.commands = snapshot.commands.map { $0.id == updated.id ? updated : $0 }
            checkpoint()
        } catch { show(error) }
    }

    private func setPending(_ value: DraftRequest?) throws {
        guard !stopped else { throw ClientError.changedAccount }
        let record = Outstanding(request: value, reply: value == nil ? nil : pendingReply)
        try cache.save(record, as: "outstanding")
        pending = value
    }

    // A confirmed collision is terminal for this ID. Restore the original editing
    // surface, including after a restart, without issuing another request.
    private func restoreConflict(_ request: DraftRequest) throws {
        guard pending == request, !stopped else { return }
        try setPending(nil)
        if let source = pendingReply {
            drafts[source] = request.body
        } else {
            composeSIM = request.simId
            composeRecipient = request.recipient
            composeText = request.body
        }
        pendingReply = nil
        alert = "请求编号已被其他短信使用，当前内容已恢复为草稿。请先核对发件记录。"
    }

    @discardableResult
    private func confirm(_ command: Command, for request: DraftRequest) throws -> Bool {
        guard command.requestId == request.requestId else { throw ClientError.invalidResponse }
        guard command.simId == request.simId, command.recipient == request.recipient,
              command.body.utf8.elementsEqual(request.body.utf8) else {
            try restoreConflict(request)
            return false
        }
        // A foreground poll can resolve the request before its original response arrives.
        guard pending == request, !stopped else { return false }
        try setPending(nil)
        commandRevision += 1
        snapshot.commands.removeAll { $0.id == command.id }
        snapshot.commands.insert(command, at: 0)
        if let source = pendingReply {
            if drafts[source] == request.body { drafts[source] = nil }
        } else if composeSIM == request.simId && Phone.international(composeRecipient) == request.recipient
            && composeText == request.body {
            composeText = ""
            composeRecipient = ""
            composeSIM = ""
        }
        pendingReply = nil
        checkpoint()
        return true
    }

    func send(sim: SIM, number: String, text: String, replyingTo source: RecordKey? = nil) async -> RecordKey? {
        guard pending == nil, !sending, !stopped else { return nil }
        guard let card = canSend.first(where: { $0.id == sim.id }),
              card.deviceId == sim.deviceId, card.simKey == sim.simKey,
              let recipient = Phone.international(number),
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              text.unicodeScalars.count <= 1600 else {
            alert = "请确认发送卡、带国家区号的完整号码和正文。"
            return nil
        }
        if let source, source != RecordKey(device: card.deviceId, sim: card.simKey, sender: recipient) {
            alert = "会话与原 SIM 或号码不匹配，已停止发送。"
            return nil
        }
        pendingReply = source
        let request = DraftRequest(requestId: UUID().uuidString.lowercased(),
                                   simId: card.id, recipient: recipient, body: text)
        do { try setPending(request) }
        catch { alert = "无法安全保存发送请求，已停止提交。"; return nil }
        return await submit(request, reconcile: false)
    }

    func resolvePending() async -> RecordKey? {
        guard let pending else { return nil }
        return await submit(pending, reconcile: true)
    }

    // Never mint another key for an uncertain POST. A second POST needs an explicit user action
    // and a confirmed 404 from the lookup, even across an application restart.
    private func submit(_ request: DraftRequest, reconcile: Bool) async -> RecordKey? {
        guard !sending, !stopped else { return nil }
        sending = true
        defer { sending = false }
        var posting = !reconcile
        do {
            if reconcile {
                do {
                    let prior: Command = try await api.request("/commands/request/\(request.requestId)")
                    return try confirm(prior, for: request) ? prior.key : nil
                } catch let error as ClientError where error.status == 404 {
                    guard pending == request else { return nil }
                    posting = true
                }
            }
            let command: Command = try await api.request("/commands", method: "POST", body: request.payload)
            return try confirm(command, for: request) ? command.key : nil
        } catch {
            if posting, pending == request, let rejected = error as? ClientError,
               case let .rejected(status, code, _) = rejected,
               [400, 403, 429].contains(status) ||
               (status == 409 && ["idempotency_conflict", "sim_unavailable", "send_not_enabled"].contains(code)) {
                let rejection = error
                do {
                    if status == 409 && code == "idempotency_conflict" {
                        try restoreConflict(request)
                    } else {
                        try setPending(nil)
                        pendingReply = nil
                        show(rejection)
                    }
                } catch { show(ClientError.storage) }
            } else if !stopped && pending == request {
                alert = "提交结果待核对。请使用原请求继续，不要重新发送。"
            }
            return nil
        }
    }

    func setRegistration(_ token: String, force: Bool = false) async {
        guard !stopped, !registering, force || credentials.subscription != nil,
              force || appliedToken != token else { return }
        registering = true
        deferredToken = nil
        defer { registering = false }
        // The server replaces the old subscription and its jobs during rotation.
        // Finish checking already displayed IDs while they are still queryable.
        if credentials.subscription != nil && appliedToken != token {
            guard await Notifications.shared.reconcile(self) else {
                if !stopped { deferredToken = token }
                return
            }
            guard !stopped else { return }
        }
        do {
            struct Subscription: Decodable { let id: String }
            let result: Subscription = try await api.request("/push/native/register", method: "POST",
                                                              body: ["platform": "apns", "token": token])
            guard !stopped else { return }
            var next = credentials
            next.subscription = result.id
            try Keychain.save(next)
            credentials = next
            appliedToken = token
        } catch { show(error) }
    }

    func disableNotifications() async {
        guard let id = credentials.subscription, !registering else { return }
        registering = true
        defer { registering = false }
        do {
            do { try await api.write("/push/native/\(id)", method: "DELETE") }
            catch let error as ClientError where error.status == 404 {}
            guard !stopped else { return }
            var next = credentials
            next.subscription = nil
            try Keychain.save(next)
            credentials = next
            appliedToken = nil
            deferredToken = nil
            Notifications.shared.signOut()
        } catch { show(error) }
    }
}
