import XCTest
import KeyguardShared
@testable import KeyguardUI

@MainActor
final class AuthRequestModelTests: XCTestCase {
    func testReappearingKeepsSnapshotAndObservation() {
        let source = FakeAuthRequestSource()
        let model = AuthRequestModel(session: source)
        XCTAssertFalse(model.snapshot.loaded)
        model.start()
        let loaded = snapshot(reloadActionId: "reload")
        source.onChange?(loaded)

        // Coming back from a pushed request or another tab calls start again.
        model.start()
        XCTAssertTrue(model.snapshot === loaded)
        XCTAssertEqual(source.observations, 1)
        XCTAssertEqual(source.cancellations, 0)
        XCTAssertEqual(source.closes, 0)
        model.invokeAction("request.1:onclick")
        XCTAssertEqual(source.actions, ["request.1:onclick"])
    }

    func testReloadInvokesOnlyTheOfferedAction() {
        let source = FakeAuthRequestSource()
        let model = AuthRequestModel(session: source)
        model.start()
        model.reload()
        source.onChange?(snapshot(reloadActionId: nil))
        model.reload()
        XCTAssertEqual(source.actions, [])

        source.onChange?(snapshot(reloadActionId: "reload"))
        model.reload()
        XCTAssertEqual(source.actions, ["reload"])
    }

    func testSessionCloseFinishesAndIgnoresLaterUpdates() {
        let source = FakeAuthRequestSource()
        let model = AuthRequestModel(session: source)
        model.start()
        let answered = snapshot(reloadActionId: "reload")
        source.onChange?(answered)
        source.onClose?()

        XCTAssertTrue(model.finished)
        XCTAssertEqual(source.cancellations, 1)
        XCTAssertEqual(source.closes, 1)
        // The screen keeps the last state while it dismisses.
        source.onChange?(snapshot(reloadActionId: "late"))
        XCTAssertTrue(model.snapshot === answered)
        model.invokeAction("actions:confirm")
        model.reload()
        XCTAssertEqual(source.actions, [])
    }

    func testSynchronousCompletionCancelsObservation() {
        let source = FakeAuthRequestSource()
        source.completeImmediately = true
        let model = AuthRequestModel(session: source)
        model.start()
        XCTAssertTrue(model.finished)
        XCTAssertEqual(source.cancellations, 1)
        XCTAssertEqual(source.closes, 1)
        model.invokeAction("actions:deny")
        XCTAssertEqual(source.actions, [])
    }

    func testReleasingModelClosesSessionAndObservation() {
        let source = FakeAuthRequestSource()
        var model: AuthRequestModel? = AuthRequestModel(session: source)
        model?.start()
        weak var released = model
        model = nil

        XCTAssertNil(released)
        XCTAssertEqual(source.cancellations, 1)
        XCTAssertEqual(source.closes, 1)
    }

    func testClosingDropsCallbacksAndCancelsOnlyOnce() {
        let source = FakeAuthRequestSource()
        let model = AuthRequestModel(session: source)
        model.start()
        model.close()
        model.close()
        source.onClose?()
        model.start()
        model.invokeAction("late")

        XCTAssertFalse(model.finished)
        XCTAssertEqual(source.observations, 1)
        XCTAssertEqual(source.cancellations, 1)
        XCTAssertEqual(source.closes, 1)
        XCTAssertEqual(source.actions, [])
    }

    private func snapshot(reloadActionId: String?) -> AuthRequestScreenSnapshot {
        AuthRequestScreenSnapshot(loaded: true, reloading: false, reloadActionId: reloadActionId, rows: [])
    }
}

@MainActor
private final class FakeAuthRequestSource: AuthRequestSource {
    var completeImmediately = false
    var onChange: ((AuthRequestScreenSnapshot) -> Void)?
    var onClose: (() -> Void)?
    var observations = 0
    var cancellations = 0
    var closes = 0
    var actions: [String] = []

    func subscribe(
        onChange: @escaping (AuthRequestScreenSnapshot) -> Void,
        onClose: @escaping () -> Void
    ) -> BridgeObservation {
        observations += 1
        self.onChange = onChange
        self.onClose = onClose
        if completeImmediately { onClose() }
        return BridgeObservation(cancel: { [weak self] in self?.cancellations += 1 })
    }

    func invokeAction(id: String) { actions.append(id) }
    func close() { closes += 1 }
}
