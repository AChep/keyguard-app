import XCTest
@testable import KeyguardUI

final class LocalizationTests: XCTestCase {
    #if os(iOS)
    @MainActor
    func testBrowserGuideUsesTheExtensionsActionAndSkipsScanningAfterAScan() {
        let label = L10n.browserExtensionPhoneUseButton
        let show = L10n.browserExtensionPhoneShowQrButton
        let guide = L10n.phoneShareScanText(label, show)
        XCTAssertTrue(guide.contains(label))
        XCTAssertTrue(guide.contains(show))
        XCTAssertNotEqual(L10n.phoneShareScanStepTitle, L10n.phoneShareCheckStepTitle)
        XCTAssertNotEqual(L10n.phoneShareVerifyStepText, L10n.phoneShareScannedVerifyStepText)
        XCTAssertFalse(L10n.vaultShareVerifyStepTitle.isEmpty)
    }

    @MainActor
    func testWebShareAddressStaysIsolatedInTheGuideAndReview() {
        let address = L10n.isolatedWebShareAddress
        XCTAssertEqual(address, "\u{2066}keyguard.dev/receive/\u{2069}")
        for message in [
            L10n.webShareScanText(address), L10n.scanqrConfirmWebText(address), L10n.webShareReviewWarning(address),
        ] {
            XCTAssertTrue(message.contains(address))
        }
    }

    #endif

    @MainActor
    func testWebShareCountsUseIndependentPluralForms() {
        XCTAssertTrue(L10n.webShareDataSent("2.5 MiB").contains("2.5 MiB"))
        XCTAssertTrue(L10n.webShareClosingIn("0:10").contains("0:10"))
        let localization = AppLocalization.shared
        let originalLanguage = localization.languageTag
        defer { localization.languageTag = originalLanguage }
        localization.languageTag = "en"

        for (fields, files, expected) in [
            (0, 1, "0 fields · 1 attachment"),
            (1, 0, "1 field · 0 attachments"),
            (1, 2, "1 field · 2 attachments"),
            (2, 1, "2 fields · 1 attachment"),
        ] {
            let summary = L10n.webShareSelectionSummary(
                L10n.webShareFieldsCountPlural(fields), L10n.webShareAttachmentsCountPlural(files))
            XCTAssertEqual(summary, expected)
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
