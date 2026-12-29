import Foundation
import XCTest
@testable import SIMLink

final class ContractTests: XCTestCase {
    private struct Fixture: Decodable {
        let messages: [Incoming]
        let commands: [Command]
        let devices: [Device]
        let sims: [SIM]
        let calls: [CallRecord]
    }

    func testSharedMobileContract() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "mobile", withExtension: "json"))
        let rows = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: url))
        var snapshot = Snapshot()
        snapshot.devices = rows.devices
        snapshot.sims = rows.sims
        XCTAssertEqual(ThreadSummary.collect(messages: rows.messages, commands: rows.commands).count, 3)
        XCTAssertEqual(rows.messages.first?.key, rows.commands.first?.key)
        XCTAssertEqual(rows.commands.first?.state, "unknown")
        XCTAssertEqual(rows.commands.first?.parts, [-1, nil])
        XCTAssertEqual(rows.sims.first?.id, rows.sims.last?.historyTargetId)
        XCTAssertTrue(snapshot.canSend(try XCTUnwrap(rows.sims.first)))
        XCTAssertFalse(snapshot.canSend(try XCTUnwrap(rows.sims.last)))
        XCTAssertTrue(rows.messages[1].isRead)
        XCTAssertEqual(rows.messages.last?.key.legacySubscription, 3)
        let call = try XCTUnwrap(rows.calls.first)
        XCTAssertNil(call.number)
        XCTAssertNil(call.viewedAt)
    }
}
