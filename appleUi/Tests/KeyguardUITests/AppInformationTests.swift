import XCTest
@testable import KeyguardUI

final class AppInformationTests: XCTestCase {
    @MainActor
    func testMissingBundleFieldsDoNotProduceEmptyParentheses() {
        XCTAssertEqual(AppInformationModel.formatAppVersion(version: "3.2.1", build: nil), "3.2.1")
        XCTAssertEqual(AppInformationModel.formatAppVersion(version: "3.2.1", build: ""), "3.2.1")
        XCTAssertEqual(AppInformationModel.formatAppVersion(version: nil, build: nil), L10n.unknown)
    }
}
