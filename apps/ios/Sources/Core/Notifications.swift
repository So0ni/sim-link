import Foundation
import Observation
import UIKit
import UserNotifications

struct RemoteEvent: Equatable, Sendable, Identifiable {
    let id = UUID()
    let sessionID: String
    let key: String
    let dismissal: Bool
    let reply: String?

    init?(_ info: [AnyHashable: Any], reply: String? = nil) {
        guard let key = info["eventKey"] as? String, let session = info["sessionId"] as? String,
              !session.isEmpty,
              key.range(of: #"^(message:[1-9][0-9]{0,15}|call:[1-9][0-9]{0,15}|test:[a-zA-Z0-9-]+)$"#,
                        options: .regularExpression) != nil else { return nil }
        sessionID = session
        self.key = key
        dismissal = (info["action"] as? String) == "dismiss"
        self.reply = key.hasPrefix("message:") ? reply : nil
    }

    var sequence: Int? { key.split(separator: ":").last.flatMap { Int($0) } }
}

@MainActor @Observable
final class Notifications {
    static let shared = Notifications()
    var route: RemoteEvent?
    var token: String?
    var registrationID = UUID()
    #if SIMLINK_APNS
    static let configured = true
    #else
    static let configured = false
    #endif
    var failure: String?
    var requested = false

    private let center = UNUserNotificationCenter.current()

    func enable() async {
        failure = nil
        do {
            guard try await center.requestAuthorization(options: [.alert, .badge, .sound]) else {
                failure = "请在系统设置中允许 SIMLink 通知。"
                return
            }
            requested = true
            UIApplication.shared.registerForRemoteNotifications()
        } catch { failure = "无法获取系统通知权限。" }
    }

    func signOut() {
        requested = false
        token = nil
        route = nil
        center.removeAllDeliveredNotifications()
        center.setBadgeCount(0) { _ in }
        UIApplication.shared.unregisterForRemoteNotifications()
    }

    func remove(_ keys: [String], session: String) async {
        let target = Set(keys)
        let delivered = await center.deliveredNotifications()
        let ids = delivered.compactMap { item -> String? in
            guard let event = RemoteEvent(item.request.content.userInfo),
                  event.sessionID == session, target.contains(event.key) else { return nil }
            return item.request.identifier
        }
        if !ids.isEmpty { center.removeDeliveredNotifications(withIdentifiers: ids) }
    }

    @discardableResult
    func reconcile(_ workspace: Workspace) async -> Bool {
        struct Status: Decodable { let dismiss: [String] }
        struct Summary: Decodable { let sessionId: String; let unreadCount: Int }
        let session = workspace.credentials.sessionID
        let delivered = await center.deliveredNotifications()
        let keys = Set(delivered.compactMap { item -> String? in
            guard let event = RemoteEvent(item.request.content.userInfo),
                  event.sessionID == session, !event.key.hasPrefix("test:") else { return nil }
            return event.key
        })
        let tags = Array(keys)
        for start in stride(from: 0, to: tags.count, by: 100) {
            let batch = Array(tags.dropFirst(start).prefix(100))
            guard let result: Status = try? await workspace.api.request(
                "/push/notifications/status", method: "POST", body: ["tags": batch]
            ) else { return false }
            await remove(result.dismiss.filter { batch.contains($0) }, session: session)
        }
        if let summary: Summary = try? await workspace.api.request("/messages/summary"),
           summary.sessionId == session, (try? Keychain.load()?.sessionID) == session {
            try? await center.setBadgeCount(summary.unreadCount)
        }
        return true
    }
}

private final class NotificationDelegate: NSObject, UNUserNotificationCenterDelegate {
    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        guard let event = RemoteEvent(notification.request.content.userInfo),
              !event.dismissal, (try? Keychain.load()?.sessionID) == event.sessionID else { return [] }
        return [.banner, .sound, .list]
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                didReceive response: UNNotificationResponse) async {
        let action = response.actionIdentifier
        guard action == UNNotificationDefaultActionIdentifier || action == "REPLY" else { return }
        let text = (response as? UNTextInputNotificationResponse)?.userText
        guard let event = RemoteEvent(response.notification.request.content.userInfo, reply: text),
              !event.dismissal, (try? Keychain.load()?.sessionID) == event.sessionID else { return }
        center.removeDeliveredNotifications(withIdentifiers: [response.notification.request.identifier])
        await MainActor.run { Notifications.shared.route = event }
    }
}

@MainActor
final class AppDelegate: NSObject, UIApplicationDelegate {
    private let delegate = NotificationDelegate()

    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = delegate
        let reply = UNTextInputNotificationAction(identifier: "REPLY", title: "回复",
            options: [.authenticationRequired, .foreground], textInputButtonTitle: "核对",
            textInputPlaceholder: "打开 SIMLink 确认原卡并发送")
        center.setNotificationCategories([
            UNNotificationCategory(identifier: "MESSAGE", actions: [reply], intentIdentifiers: []),
            UNNotificationCategory(identifier: "CALL", actions: [], intentIdentifiers: []),
            UNNotificationCategory(identifier: "TEST", actions: [], intentIdentifiers: [])
        ])
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        Notifications.shared.token = token.map { String(format: "%02x", $0) }.joined()
        Notifications.shared.registrationID = UUID()
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        Notifications.shared.requested = false
        Notifications.shared.failure = "无法注册 APNs，请检查应用签名、推送权限和网络。"
    }

    func application(_ application: UIApplication, didReceiveRemoteNotification info: [AnyHashable: Any],
                     fetchCompletionHandler handler: @escaping (UIBackgroundFetchResult) -> Void) {
        guard let event = RemoteEvent(info), event.dismissal else { handler(.noData); return }
        Task {
            await Notifications.shared.remove([event.key], session: event.sessionID)
            handler(.newData)
        }
    }
}
