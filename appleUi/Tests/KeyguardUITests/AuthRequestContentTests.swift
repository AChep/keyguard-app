import XCTest
import KeyguardShared
@testable import KeyguardUI

final class AuthRequestContentTests: XCTestCase {
    func testDetailSplitsAtBreaksAndMovesTheHintUnderItsCard() {
        let sections = authRequestSections([
            row("account", .field),
            row("details:row:0", .vaultItem),
            row("details:row:1", .vaultItem),
            row("section", .section),
            row("fingerprint", .vaultItem),
            row("fingerprint_note", .hint),
            row("actions", .actions),
        ])

        XCTAssertEqual(sections.map(\.id), ["account", "fingerprint", "actions"])
        XCTAssertEqual(
            sections.map { $0.rows.map(\.id) },
            [
                ["account", "details:row:0", "details:row:1"], ["fingerprint"], ["actions"],
            ])
        XCTAssertEqual(sections.map { $0.hints.map(\.id) }, [[], ["fingerprint_note"], []])
    }

    func testBannerStaysAsARowAndARowAfterAHintStartsANewCard() {
        let sections = authRequestSections([
            row("section", .section),
            row("expired", .note, severity: .warning),
            row("first", .vaultItem),
            row("hint", .hint),
            row("second", .vaultItem),
        ])

        XCTAssertEqual(sections.map { $0.rows.map(\.id) }, [["expired", "first"], ["second"]])
        XCTAssertEqual(sections.map { $0.hints.map(\.id) }, [["hint"], []])
    }

    func testListKeepsRequestsInOneCard() {
        let sections = authRequestSections([row("request.1", .request), row("request.2", .request)])
        XCTAssertEqual(sections.map { $0.rows.map(\.id) }, [["request.1", "request.2"]])
        XCTAssertTrue(authRequestSections([]).isEmpty)
    }

    func testDeviceSymbols() {
        XCTAssertEqual(authRequestDeviceSymbol(.cli), "terminal")
        XCTAssertEqual(authRequestDeviceSymbol(.extension), "puzzlepiece.extension")
        XCTAssertEqual(authRequestDeviceSymbol(.browser), "globe")
        XCTAssertEqual(authRequestDeviceSymbol(.android), keyguardPlatformSymbol("android"))
        XCTAssertEqual(authRequestDeviceSymbol(.ios), keyguardPlatformSymbol("ios"))
        XCTAssertEqual(authRequestDeviceSymbol(.macos), keyguardPlatformSymbol("macos"))
        XCTAssertEqual(authRequestDeviceSymbol(.windows), keyguardPlatformSymbol("windows"))
        XCTAssertEqual(authRequestDeviceSymbol(.linux), keyguardPlatformSymbol("linux"))
        XCTAssertEqual(authRequestDeviceSymbol(.other), keyguardPlatformSymbol(""))
        XCTAssertEqual(authRequestDeviceSymbol(nil), keyguardPlatformSymbol(""))
    }

    func testCountdownMatchesSharedFormat() {
        let expiration = Date(timeIntervalSince1970: 1_000_000)
        func text(_ left: TimeInterval) -> String {
            authRequestCountdownText(until: expiration, now: expiration.addingTimeInterval(-left))
        }
        XCTAssertEqual(text(600), "10:00")
        XCTAssertEqual(text(299.9), "4:59")
        XCTAssertEqual(text(60), "1:00")
        XCTAssertEqual(text(59.9), "59")
        XCTAssertEqual(text(5), "5")
        XCTAssertEqual(text(0), "0")
        XCTAssertEqual(text(-10), "0")
    }

    func testSubtitleCountsWholeUnitsAfterTheAddress() {
        let created = Date(timeIntervalSince1970: 1_000_000)
        func subtitle(_ ip: String?, _ elapsed: TimeInterval) -> String {
            authRequestSubtitle(ipAddress: ip, creationDate: created, now: created.addingTimeInterval(elapsed))
        }
        XCTAssertEqual(subtitle(nil, 0), L10n.relativeTimeJustNowShort)
        XCTAssertEqual(subtitle(nil, 59), L10n.relativeTimeJustNowShort)
        // A clock behind the server's does not count into the future.
        XCTAssertEqual(subtitle(nil, -30), L10n.relativeTimeJustNowShort)
        XCTAssertEqual(subtitle(nil, 179), L10n.relativeTimeMinuteShort("2"))
        XCTAssertEqual(subtitle(nil, 2 * 3600), L10n.relativeTimeHourShort("2"))
        XCTAssertEqual(subtitle(nil, 6 * 86400), L10n.relativeTimeDayShort("6"))
        XCTAssertEqual(subtitle(nil, 15 * 86400), L10n.relativeTimeWeekShort("2"))
        let twoMinutes = L10n.relativeTimeMinuteShort("2")
        XCTAssertEqual(subtitle("203.0.113.5", 120), "203.0.113.5 · \(twoMinutes)")
        XCTAssertEqual(subtitle("", 120), twoMinutes)
    }

    private func row(
        _ id: String,
        _ kind: AuthRequestRowKind,
        severity: VaultAlertSeverity? = nil
    ) -> AuthRequestRowSnapshot {
        AuthRequestRowSnapshot(
            id: id, kind: kind, title: nil, text: nil, subtitle: nil, deviceKind: nil, fingerprint: nil,
            ipAddress: nil, creationDateMs: 0, clickActionId: nil, severity: severity,
            denyText: nil, confirmText: nil, denyActionId: nil, confirmActionId: nil, expirationDateMs: 0,
            denying: false, confirming: false, vaultItem: nil)
    }
}
