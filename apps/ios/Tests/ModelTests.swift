import XCTest
@testable import SIMLink

final class ModelTests: XCTestCase {
    func testServerOriginIsCanonicalAndCredentialFree() throws {
        XCTAssertEqual(try API.normalize(" https://EXAMPLE.ORG:443/ "), "https://example.org")
        XCTAssertEqual(try API.normalize("https://example.org:8443"), "https://example.org:8443")
        for origin in ["http://example.org", "https://example.org/api", "https://a:b@example.org",
                       "https://example.org#secret", "https://example.org?q=x"] {
            XCTAssertThrowsError(try API.normalize(origin))
        }
    }

    func testNumberAndDialSafety() {
        XCTAssertEqual(Phone.international("+1 (202) 555-0101"), "+12025550101")
        XCTAssertNil(Phone.international("2025550101"))
        XCTAssertNil(Phone.international("Example"))
        XCTAssertNil(Phone.dial("*21*123#"))
        XCTAssertNil(Phone.dial("tel:+12025550101"))
        XCTAssertEqual(Phone.dial("202 555 0101")?.absoluteString, "tel:2025550101")
    }

    func testNoImplicitSIMSwitchAndNoLegacyMerge() {
        let keys = [
            RecordKey(device: "a", sim: "old", sender: "+12025550108"),
            RecordKey(device: "a", sim: "new", sender: "+12025550108"),
            RecordKey(device: "b", sim: "new", sender: "+12025550108"),
            RecordKey(device: "a", sim: nil, subscription: 1, sender: "+12025550108"),
            RecordKey(device: "a", sim: nil, subscription: 2, sender: "+12025550108")
        ]
        XCTAssertEqual(Set(keys).count, keys.count)
        XCTAssertEqual(keys[0], RecordKey(device: "a", sim: "old", sender: "+1 (202) 555-0108"))
    }

    func testSearchRoutesAndCopiesTheSameMatchingMessage() throws {
        func incoming(_ sequence: Int, _ body: String) -> Incoming {
            Incoming(sequence: sequence, receivedAt: sequence, deviceId: "phone", sender: "+1 202 555 0108",
                     body: body, simKey: "work", subscriptionId: 2, readVersion: 0, isRead: false)
        }
        let items = [incoming(1, "周六看展"), incoming(2, "看展改到周日"), incoming(3, "北门见")]
        let thread = try XCTUnwrap(ThreadSummary.collect(messages: items, commands: []).first)
        let hit = try XCTUnwrap(ThreadPreview(thread, search: "看展"))
        XCTAssertEqual(hit.target, "message:2")
        XCTAssertEqual(hit.item.body, items[1].body)
        XCTAssertEqual(hit.id, items[1].key)
        let number = try XCTUnwrap(ThreadPreview(thread, search: "(202) 555-0108"))
        XCTAssertNil(number.target)
        XCTAssertEqual(number.item.body, items[2].body)
        XCTAssertNil(ThreadPreview(thread, search: "未匹配"))
        XCTAssertNil(ThreadPreview(thread, search: "-"))
    }

    func testReadVersionAndViewedTimeNeverRegress() {
        var snapshot = Snapshot()
        snapshot.messages[1] = Incoming(sequence: 1, receivedAt: 1, deviceId: "a", sender: "Test", body: "Sample",
                                         simKey: nil, subscriptionId: nil, readVersion: 1, isRead: false)
        snapshot.apply(Reading(sequence: 1, readVersion: 3, isRead: true))
        snapshot.apply(Reading(sequence: 1, readVersion: 2, isRead: false))
        XCTAssertEqual(snapshot.messages[1]?.isRead, true)
        var call = CallRecord(sequence: 1, startedAt: 1, durationSeconds: 0, number: nil, simKey: nil,
                              deviceId: "a", outcome: "missed", viewedAt: 9)
        snapshot.merge(call)
        call.viewedAt = nil
        snapshot.merge(call)
        XCTAssertEqual(snapshot.calls[1]?.viewedAt, 9)
    }

    func testPushCannotInjectADestination() {
        XCTAssertNil(RemoteEvent(["eventKey": "message:1"]))
        for key in ["message:0", "message:-1", "message:1/1", "message:01", "call:..", "other:1"] {
            XCTAssertNil(RemoteEvent(["sessionId": "s", "eventKey": key]))
        }
        let call = RemoteEvent(["sessionId": "s", "eventKey": "call:1"], reply: "Example")
        XCTAssertNil(call?.reply)
        let message = RemoteEvent(["sessionId": "s", "eventKey": "message:1"], reply: "Example")
        XCTAssertEqual(message?.reply, "Example")
        XCTAssertEqual(message?.sequence, 1)
    }

    @MainActor
    func testSnapshotAndOriginalSubmissionAreSeparate() throws {
        let credentials = Credentials(origin: "https://example.org", cookie: "", sessionID: "example")
        let cache = try LocalStore(credentials, memoryOnly: true)
        let request = DraftRequest(requestId: UUID().uuidString.lowercased(), simId: "a",
                                   recipient: "+12025550101", body: "Example")
        try cache.save(request, as: "outstanding")
        try cache.save(Snapshot(), as: "recent")
        XCTAssertEqual(try cache.read("outstanding", as: DraftRequest.self), request)
        try cache.clear()
        XCTAssertNil(try cache.read("outstanding", as: DraftRequest.self))
    }
}
