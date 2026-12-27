import Foundation
import XCTest
@testable import KeyguardUI

final class FeatureObservationTests: XCTestCase {
    @MainActor
    func testAddFormRejectsOldCompletion() async throws {
        var cancellations = 0
        var completions: [() -> Void] = []
        let model = AddFormModel(
            coreProvider: { fatalError("An observation test must not access the user's vault") }
        )
        for _ in 0..<2 {
            model.startAddFormObservation() { _, onClose in
                completions.append(onClose)
                return BridgeObservation(cancel: { cancellations += 1 })
            }
        }
        XCTAssertTrue(model.isAddFormActive)
        completions[0]()
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertFalse(model.addFormDidSave)
        completions[1]()
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertTrue(model.addFormDidSave)
        model.stopAddFormObservation()
        completions[1]()
        try await Task.sleep(for: .milliseconds(20))
        XCTAssertFalse(model.addFormDidSave)
        XCTAssertFalse(model.isAddFormActive)
        XCTAssertEqual(cancellations, 2)
    }
}
