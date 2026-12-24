import KeyguardShared
import XCTest
@testable import KeyguardUI

final class YubiKeyEnrollmentModelTests: XCTestCase {
    @MainActor
    func testLeavingDuringInspectionDiscardsStaleResultsAndAllowsAnotherAttempt() async throws {
        let model = YubiKeyEnrollmentModel()
        var canceled = false
        var finish: ((Bool?, YubiKeyEnrollmentErrorSnapshot?) -> Void)?
        model.inspect(slot: 1) { callback in
            finish = callback
            return BridgeObservation { canceled = true }
        }
        model.update { _ in
            XCTFail("Cannot begin another operation while inspecting")
            return BridgeObservation {}
        }
        XCTAssertTrue(model.isBusy)
        finish?(false, nil)
        model.stop()
        XCTAssertTrue(canceled)
        model.inspect(slot: 2) { callback in
            callback(false, nil)
            return BridgeObservation {}
        }
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertFalse(model.isBusy)
        XCTAssertEqual(model.confirmation?.slot, 2)
        XCTAssertEqual(model.confirmation?.configured, false)
        model.stop()
        XCTAssertNil(model.confirmation)
    }

    @MainActor
    func testDismissedScreenDoesNotShowLateRetry() async throws {
        let model = YubiKeyEnrollmentModel()
        let error = YubiKeyEnrollmentErrorSnapshot(
            slot: 1, title: "Title", text: "Message", details: "Details", retryWithExistingSlot: true)
        var finish: ((YubiKeyEnrollmentErrorSnapshot?) -> Void)?
        model.update { callback in
            finish = callback
            return BridgeObservation {}
        }
        model.stop()
        finish?(error)
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertNil(model.error)
        XCTAssertFalse(model.isBusy)
    }
}
