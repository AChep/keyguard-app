import Foundation
import Observation
import KeyguardShared
import XCTest
@testable import KeyguardUI

final class SendDetailSessionModelTests: XCTestCase {
    @MainActor
    func testBadgeTicksInvalidateOnlyTheCodeRow() async throws {
        let source = SendDetailSessionProbe()
        let model = SendDetailModel.sendDetail { _ in source }
        model.setTarget(target("A"))
        source.onChange?(snapshot("A"))
        source.onTotpChange?(totp("A", code: "123456"))
        try await settle()
        let frame = try XCTUnwrap(model.detail)
        let detailChanged = expectation(description: "Detail frame stays unchanged")
        detailChanged.isInverted = true
        let rowChanged = expectation(description: "Code row observes its badge")
        withObservationTracking {
            _ = model.detail
        } onChange: {
            detailChanged.fulfill()
        }
        withObservationTracking {
            _ = frame.totp.state(itemId: "A", rowId: "otp")
        } onChange: {
            rowChanged.fulfill()
        }

        source.onTotpChange?(totp("A", code: "654321"))
        await fulfillment(of: [rowChanged, detailChanged], timeout: 0.1)
        XCTAssertEqual(frame.totp.state(itemId: "A", rowId: "otp")?.codeRaw, "654321")
        XCTAssertNil(frame.totp.state(itemId: "B", rowId: "otp"))
        model.stop()
    }

    @MainActor
    func testReplacementAndLockKeepBadgesWithTheirOwnPresentation() async throws {
        var sources: [SendDetailSessionProbe] = []
        let model = SendDetailModel.sendDetail { _ in
            let source = SendDetailSessionProbe()
            sources.append(source)
            return source
        }
        model.setTarget(target("same", account: "A"))
        sources[0].onChange?(snapshot("same"))
        sources[0].onTotpChange?(totp("same", code: "123456"))
        try await settle()
        let oldActions = model.actions(owner: try XCTUnwrap(model.identity))
        model.setTarget(target("same", account: "B"))
        sources[1].onChange?(snapshot("same"))
        sources[1].onTotpChange?(totp("same", code: "654321"))
        try await settle()
        sources[0].onChange?(snapshot("late"))
        sources[0].onTotpChange?(totp("same", code: "000000"))
        oldActions { $0.sendCopy() }
        try await settle()
        XCTAssertEqual(model.detail?.detail.sendId, "same")
        XCTAssertEqual(model.detail?.totp.state(itemId: "same", rowId: "otp")?.codeRaw, "654321")
        XCTAssertTrue(sources[1].actions.isEmpty)
        XCTAssertEqual(sources[0].cancellations, 1)

        sources[1].onChange?(.companion.empty)
        sources[1].onTotpChange?(nil)
        try await settle()
        XCTAssertEqual(model.detail?.detail, .companion.empty)
        XCTAssertNil(model.detail?.totp.value)
        model.stop()
        sources[1].onChange?(snapshot("late"))
        sources[1].onTotpChange?(totp("same", code: "000000"))
        try await settle()
        XCTAssertNil(model.detail)
        XCTAssertEqual(sources[1].cancellations, 1)
    }

    private func target(_ id: String, account: String = "account") -> ItemDetailTarget {
        ItemDetailTarget(itemId: id, accountId: account)
    }

    private func snapshot(_ id: String) -> SendDetailSnapshot {
        SendDetailSnapshot(
            sendId: id, title: id, typeIcon: "Item", canCopy: true, canShare: true, canEdit: false,
            isLoading: false, notFound: false, actions: [], items: [])
    }

    private func totp(_ id: String, code: String) -> SendDetailTotpSnapshot {
        SendDetailTotpSnapshot(
            sendId: id,
            states: [
                "otp": TotpFieldSnapshot(
                    groups: [[code]], codeRaw: code, isLoading: false, isError: false,
                    isTimeBased: true, counterText: "20", progress: 0.5)
            ])
    }

    private func settle() async throws {
        try await Task.sleep(for: .milliseconds(20))
    }
}

@MainActor
private final class SendDetailSessionProbe: SendDetailSessionSource {
    var onChange: ((SendDetailSnapshot) -> Void)?
    var onTotpChange: ((SendDetailTotpSnapshot?) -> Void)?
    var cancellations = 0
    var actions: [String] = []

    func subscribe(
        onChange: @escaping (SendDetailSnapshot) -> Void,
        onTotpChange: @escaping (SendDetailTotpSnapshot?) -> Void
    ) -> BridgeObservation {
        self.onChange = onChange
        self.onTotpChange = onTotpChange
        return BridgeObservation { [weak self] in self?.cancellations += 1 }
    }

    func invokeAction(id: String) { actions.append(id) }
    func sendCopy() { actions.append("copy") }
    func sendShare() { actions.append("share") }
    func sendEdit() { actions.append("edit") }
}
