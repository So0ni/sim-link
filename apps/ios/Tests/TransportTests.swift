import Foundation
import XCTest
@testable import SIMLink

// Exercise Foundation's HTTP request construction. Nothing reaches a socket.
private final class TestEndpoint: URLProtocol, @unchecked Sendable {
    static let cookie = "__Host-simlink=" + String(repeating: "t", count: 43)
    static let conflictCookie = "__Host-simlink=" + String(repeating: "c", count: 43)
    static let proxyCookie = "__Host-simlink=" + String(repeating: "p", count: 43)
    private static let host = "native-test.example"

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        guard let url = request.url, url.host == Self.host, url.scheme == "https" else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        var headers = ["Content-Type": "application/json"]
        let response: [String: Any]
        var code = 200
        let path = url.path
        let origin = "https://" + Self.host
        let writing = request.httpMethod != "GET"
        let login = path == "/api/v1/auth/login"
        let cookie = request.value(forHTTPHeaderField: "Cookie")
        let expectedCookies = cookie == Self.cookie || cookie == Self.conflictCookie || cookie == Self.proxyCookie
        let expectedOrigin = request.value(forHTTPHeaderField: "Origin") == origin
        let expectedCSRF = request.value(forHTTPHeaderField: "X-CSRF-Token") == "sample"
        if writing && (!expectedOrigin || (!login && !expectedCSRF)) {
            code = 403
            response = ["error": "csrf_rejected"]
        } else if !login && !expectedCookies {
            code = 401
            response = ["error": "session_expired"]
        } else if login {
            headers["Set-Cookie"] = Self.cookie + "; Secure; HttpOnly; Path=/; SameSite=Lax"
            response = ["csrfToken": "sample"]
        } else if path == "/api/v1/auth/session" {
            response = ["id": "fixture", "csrfToken": "sample"]
        } else if path == "/api/v1/auth/resume" {
            response = ["ok": true]
        } else if path == "/api/v1/commands" && request.httpMethod == "POST" && cookie != Self.cookie {
            code = 409
            response = ["error": cookie == Self.conflictCookie ? "idempotency_conflict" : "proxy_error"]
        } else if path == "/api/v1/commands" && request.httpMethod == "POST" {
            client?.urlProtocol(self, didFailWithError: URLError(.timedOut))
            return
        } else if path.hasPrefix("/api/v1/commands/request/") && !writing {
            response = [
                "id": "sample", "requestId": url.lastPathComponent, "deviceId": "phone", "simId": "sim",
                "simKey": "card", "recipient": "+12025550101", "body": "Example", "state": "pending",
                "createdAt": 1000, "expiresAt": 3601000, "parts": []
            ]
        } else {
            code = 404
            response = ["error": "not_found"]
        }
        guard let http = HTTPURLResponse(url: url, statusCode: code, httpVersion: "HTTP/1.1", headerFields: headers),
              let data = try? JSONSerialization.data(withJSONObject: response) else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        client?.urlProtocol(self, didReceive: http, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }
}

final class TransportTests: XCTestCase {
    @MainActor
    func testCookieAndCSRFAcrossRestartAndLostSendResponse() async throws {
        let server = "https://native-test.example"
        let api = try API(server, protocolClasses: [TestEndpoint.self])
        try await api.login(password: "fictional-password")
        let info = try await api.verify()
        XCTAssertEqual(info.id, "fixture")
        XCTAssertEqual(api.cookie, TestEndpoint.cookie)
        let credentials = Credentials(origin: server, cookie: api.cookie, sessionID: info.id)
        let cache = try LocalStore(credentials, memoryOnly: true)
        var snapshot = Snapshot()
        let sim = SIM(id: "sim", deviceId: "phone", simKey: "card", carrier: "Test", name: "Card",
                      phoneNumber: "", state: "active", slotIndex: 0, historyTargetId: nil)
        snapshot.sims = [sim]
        snapshot.devices = [Device(id: "phone", name: "Test", presence: "online", inventoryStatus: nil,
                                   lastSeenAt: nil, sendCapability: 1, sendCapabilityAt: nil, serverTime: nil)]
        try cache.save(snapshot, as: "recent")
        let workspace = try Workspace(api: api, credentials: credentials, cache: cache)
        let stale = RecordKey(device: "phone", sim: "previous", sender: "+12025550101")
        let rejected = await workspace.send(sim: sim, number: "+12025550101", text: "Example", replyingTo: stale)
        XCTAssertNil(rejected)
        XCTAssertNil(workspace.pending)
        let result = await workspace.send(sim: sim, number: "+1 (202) 555-0101", text: "Example")
        XCTAssertNil(result)
        let original = try XCTUnwrap(workspace.pending)
        XCTAssertEqual(original.requestId, original.requestId.lowercased())
        api.stop()

        let next = try API(server, cookie: credentials.cookie, protocolClasses: [TestEndpoint.self])
        defer { next.stop() }
        _ = try await next.verify()
        let restored = try Workspace(api: next, credentials: credentials, cache: cache)
        XCTAssertEqual(restored.pending, original)
        let key = await restored.resolvePending()
        XCTAssertEqual(key?.simKey, sim.simKey)
        XCTAssertEqual(restored.snapshot.commands.first?.requestId, original.requestId)
        XCTAssertNil(restored.pending)
    }

    @MainActor
    func testCollisionRestoresOnlyTheOriginalDraftWithoutReposting() async throws {
        let server = "https://native-test.example"
        let sim = SIM(id: "sim", deviceId: "phone", simKey: "card", carrier: "Test", name: "Card",
                      phoneNumber: "", state: "active", slotIndex: 0, historyTargetId: nil)
        let target = RecordKey(device: "phone", sim: "card", sender: "+12025550101")
        var snapshot = Snapshot()
        snapshot.sims = [sim]
        snapshot.devices = [Device(id: "phone", name: "Test", presence: "online", inventoryStatus: nil,
                                   lastSeenAt: nil, sendCapability: 1, sendCapabilityAt: nil, serverTime: nil)]
        for cookie in [TestEndpoint.conflictCookie, TestEndpoint.cookie, TestEndpoint.proxyCookie] {
            let credentials = Credentials(origin: server, cookie: cookie, sessionID: "fixture")
            let api = try API(server, cookie: cookie, protocolClasses: [TestEndpoint.self])
            defer { api.stop() }
            _ = try await api.verify()
            let cache = try LocalStore(credentials, memoryOnly: true)
            try cache.save(snapshot, as: "recent")
            var workspace = try Workspace(api: api, credentials: credentials, cache: cache)
            let result = await workspace.send(sim: sim, number: target.number, text: "Another", replyingTo: target)
            XCTAssertNil(result)
            if cookie != TestEndpoint.conflictCookie {
                XCTAssertNotNil(workspace.pending)
                workspace = try Workspace(api: api, credentials: credentials, cache: cache)
                let resolved = await workspace.resolvePending()
                XCTAssertNil(resolved)
            }
            XCTAssertNil(workspace.pending)
            XCTAssertEqual(workspace.drafts[target], "Another")
            XCTAssertTrue(workspace.composeText.isEmpty)
            XCTAssertTrue(workspace.alert?.contains("草稿") == true)
            XCTAssertTrue(workspace.snapshot.commands.isEmpty)
            let restored = try Workspace(api: api, credentials: credentials, cache: cache)
            XCTAssertNil(restored.pending)
        }
    }
}
