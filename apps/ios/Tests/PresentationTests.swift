import SwiftUI
import XCTest
@testable import SIMLink

private final class DisplayEndpoint: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        guard let url = request.url, url.path == "/api/v1/devices/recoverable", request.httpMethod == "GET",
              let response = HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil,
                                             headerFields: ["Content-Type": "application/json"]) else {
            client?.urlProtocol(self, didFailWithError: URLError(.unsupportedURL))
            return
        }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(#"{"devices":[]}"#.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

// Only this XCTest target contains display fixtures. No external credentials, HTTP calls or APNs.
final class PresentationTests: XCTestCase {
    @MainActor
    func testNativeScreens() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = scene.effectiveGeometry.coordinateSpace.bounds
        window.overrideUserInterfaceStyle = .light
        window.windowLevel = .normal + 1
        window.isHidden = false
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }
        let account = Account()
        account.address = ""
        try await capture(LoginView(account: account), in: window, name: "Login")

        let credentials = Credentials(origin: "https://sim.example.com", cookie: "", sessionID: "demo")
        let cache = try LocalStore(credentials, memoryOnly: true)
        let api = try API(credentials.origin, protocolClasses: [DisplayEndpoint.self])
        defer { api.stop() }
        let sample = fixture()
        try cache.save(sample, as: "recent")
        let workspace = try Workspace(api: api, credentials: credentials, cache: cache)
        let key = try XCTUnwrap(sample.messages[1]?.key)
        XCTAssertEqual(workspace.threads.count, 5)
        try await capture(MainTabs().environment(workspace), in: window, name: "Inbox")
        workspace.drafts[key] = "好的，北门见！"
        let thread = NavigationStack(path: .constant([MessageRoute(key: key)])) {
            InboxView(compose: {})
                .navigationDestination(for: MessageRoute.self) { route in
                    ConversationView(route: route, trackReading: false)
                }
        }
        try await capture(thread.environment(workspace), in: window, name: "Conversation")
        workspace.composeSIM = "id-0"
        workspace.composeRecipient = "+1 202 555 0108"
        workspace.composeText = "好的，北门见！"
        try await capture(ComposeView(submitted: { _ in }).environment(workspace), in: window, name: "Compose")
        try await capture(MainTabs(initial: .devices).environment(workspace), in: window, name: "Devices")
        window.overrideUserInterfaceStyle = .dark
        try await capture(MainTabs(initial: .calls).environment(workspace), in: window, name: "Calls")
        try await capture(MainTabs(initial: .settings).environment(workspace), in: window, name: "Settings")
    }

    @MainActor
    private func capture<V: View>(_ view: V, in window: UIWindow, name: String) async throws {
        let host = UIHostingController(rootView: view.tint(Color.brandInk).environment(\.locale, Locale(identifier: "zh_CN")))
        window.rootViewController = host
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(600))
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        XCTAssertGreaterThan(image.size.width, 300)
        let data = try XCTUnwrap(image.pngData())
        XCTAssertGreaterThan(data.count, 8_000)
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.png")
        attachment.name = "SIMLink-" + name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func fixture() -> Snapshot {
        var result = Snapshot()
        let now = Int(Date().timeIntervalSince1970 * 1000)
        result.lastSync = Date()
        result.devices = [Device(id: "gateway", name: "留守手机", presence: "online", inventoryStatus: "available",
                                 lastSeenAt: now, sendCapability: 1, sendCapabilityAt: now, serverTime: now)]
        result.sims = ["工作卡", "生活卡"].enumerated().map { index, title in
            SIM(id: "id-\(index)", deviceId: "gateway", simKey: "card-\(index)", carrier: "示例运营商",
                name: title, phoneNumber: "", state: "active", slotIndex: index, historyTargetId: nil)
        }
        let sender = "+1 202 555 0108"
        let examples = [
            (sender, "周六上午去看展吗？", 0, 56),
            ("松林书店", "新书已经到店，为您保留到本周日。", 1, 90),
            (sender, "十点在展馆门口碰面吧。", 0, 35),
            ("星河快递", "您预订的包裹已抵达，请到服务台领取。", 1, 120),
            ("+1 202 555 0119", "文件已发出，方便时请查收。", 0, 240),
            (sender, "对了，北门离地铁站更近。", 0, 4),
            ("北岸市集", "周日的早市从八点开始，记得带上购物袋。", 1, 300)
        ]
        for (index, row) in examples.enumerated() {
            result.messages[index + 1] = Incoming(
                sequence: index + 1, receivedAt: now - row.3 * 60_000, deviceId: "gateway",
                sender: row.0, body: row.1, simKey: "card-\(row.2)", subscriptionId: row.2,
                readVersion: 0, isRead: ![1, 5].contains(index)
            )
        }
        result.commands = [
            Command(id: "command", requestId: "request", deviceId: "gateway", simId: "id-0",
                    simKey: "card-0", recipient: "+12025550108", body: "好啊！几点见？", state: "sent",
                    reason: nil, createdAt: now - 48 * 60_000, expiresAt: now + 12 * 60_000, parts: [-1])
        ]
        for index in 0..<5 {
            result.calls[index] = CallRecord(sequence: index, startedAt: now - (index + 1) * 38 * 60_000,
                durationSeconds: index % 2 == 0 ? 0 : 45, number: index == 2 ? nil : "+1 202 555 010\(index)",
                simKey: "card-\(index % 2)", deviceId: "gateway", outcome: index % 2 == 0 ? "missed" : "incoming",
                viewedAt: nil)
        }
        return result
    }
}
