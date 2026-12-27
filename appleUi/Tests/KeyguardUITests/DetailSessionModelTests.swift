import Foundation
import XCTest
@testable import KeyguardUI

final class DetailSessionModelTests: XCTestCase {
    @MainActor
    func testReplacementRejectsQueuedFramesAndOldActionsIncludingAcrossAccounts() async throws {
        var sources: [SessionProbe] = []
        let model = model { _ in
            let source = SessionProbe()
            sources.append(source)
            return source
        }
        model.setTarget(target("same", account: "A"))
        let oldOwner = try XCTUnwrap(model.identity)
        sources[0].publish?("queued A")
        model.setTarget(target("same", account: "B"))
        let newOwner = try XCTUnwrap(model.identity)
        model.setTarget(target("same", account: "B"))
        XCTAssertEqual(sources.count, 2)
        XCTAssertEqual(sources[0].cancellations, 1)
        XCTAssertNotEqual(oldOwner, newOwner)
        try await settle()
        XCTAssertNil(model.detail)
        sources[1].publish?("B")
        try await settle()
        model.perform(owner: oldOwner) { $0.actions.append("stale edit") }
        model.perform(owner: newOwner) { $0.actions.append("copy B") }
        sources[0].publish?("late A")
        try await settle()
        XCTAssertEqual(model.detail, "B")
        XCTAssertEqual(sources[1].actions, ["copy B"])
        sources[1].publish?("queued B")
        model.setTarget(nil)
        try await settle()
        XCTAssertNil(model.detail)
        XCTAssertNil(model.identity)
        XCTAssertEqual(sources[1].cancellations, 1)
    }

    @MainActor
    private func model(
        _ makeSession: @escaping (ItemDetailTarget) -> SessionProbe
    ) -> DetailSessionModel<ItemDetailTarget, String, SessionProbe> {
        DetailSessionModel(makeSession: makeSession, subscribe: { $0.subscribe($1) })
    }

    private func target(_ itemId: String, account: String) -> ItemDetailTarget {
        ItemDetailTarget(itemId: itemId, accountId: account)
    }

    private func settle() async throws {
        try await Task.sleep(for: .milliseconds(20))
    }
}

@MainActor
private final class SessionProbe {
    var publish: ((String) -> Void)?
    var actions: [String] = []
    var cancellations = 0

    func subscribe(_ callback: @escaping (String) -> Void) -> BridgeObservation {
        publish = callback
        return BridgeObservation { [weak self] in self?.cancellations += 1 }
    }
}
