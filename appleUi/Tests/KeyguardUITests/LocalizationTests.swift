import XCTest
@testable import KeyguardUI

final class LocalizationTests: XCTestCase {
    @MainActor
    func testTransferInstructionsUseTheProvidedMenuAndButtonLabels() {
        let localization = AppLocalization.shared
        let originalLanguage = localization.languageTag
        defer { localization.languageTag = originalLanguage }
        localization.languageTag = "en"

        let steps = L10n.itemShareScanText("My vault", "Options", "Receive", "example.org")
        XCTAssertTrue(steps.contains("My vault → Options → Receive"))
        XCTAssertTrue(steps.contains("example.org"))
        XCTAssertTrue(L10n.itemReceiveScanText("Scan now").contains("Scan now"))
        XCTAssertTrue(L10n.webShareSendStepText("Send now").contains("Send now"))
        XCTAssertTrue(L10n.webShareSelectedStepText("Send now").contains("Send now"))
    }

    @MainActor
    func testBackupSummaryKeepsTheSnapshotDateSeparateFromTheCount() {
        let localization = AppLocalization.shared
        let originalLanguage = localization.languageTag
        defer { localization.languageTag = originalLanguage }
        localization.languageTag = "en"

        for (count, expected) in [(1, "1 snapshot"), (3, "3 snapshots")] {
            let snapshots = L10n.prefItemAutomaticBackupsRepositorySnapshotsPlural(count)
            XCTAssertEqual(
                L10n.prefItemAutomaticBackupsRepositorySummary(snapshots, "1 January"),
                "This repository has \(expected). The latest is from 1 January.")
        }
    }

    @MainActor
    func testPluralAccessorsFollowLanguageChanges() {
        let localization = AppLocalization.shared
        let originalLanguage = localization.languageTag
        defer { localization.languageTag = originalLanguage }

        let cases = [
            ("en", ["1 word", "2 words", "21 words"]),
            ("ru", ["1 слово", "2 слова", "21 слово"]),
            ("uk", ["1 слово", "2 слова", "21 слово"]),
            ("en", ["1 word", "2 words", "21 words"]),
        ]
        for (language, expected) in cases {
            localization.languageTag = language
            XCTAssertEqual(
                [1, 2, 21].map { L10n.wordCountPlural($0) },
                expected,
                "Plural rules should follow the \(language) app language"
            )
        }
    }
}
