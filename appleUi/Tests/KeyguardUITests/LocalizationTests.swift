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
    func testHistoryAndMailboxKeepTheirCountsSeparateFromTheSummary() {
        let localization = AppLocalization.shared
        let originalLanguage = localization.languageTag
        defer { localization.languageTag = originalLanguage }

        for language in ["en", "en-US", "en-GB"] {
            localization.languageTag = language
            let summary = L10n.genericDetailPair(L10n.nativeHistoryChanged, L10n.password)
            for count in [0, 1, 2, 5, 21] {
                let extra = L10n.nativeHistoryMoreChangesPlural(count)
                let changes = count == 1 ? "change" : "changes"
                XCTAssertEqual(L10n.genericDetailPair(summary, extra), "Changed · Password · \(count) more \(changes)")
                let deliveries = count == 1 ? "delivery" : "deliveries"
                XCTAssertEqual(
                    L10n.nativeSyncMailboxRemainingPlural(count), "\(count) \(deliveries) still on the relay")
            }
            XCTAssertTrue(L10n.nativeSyncOverLimitResetText.contains("midnight UTC"))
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
