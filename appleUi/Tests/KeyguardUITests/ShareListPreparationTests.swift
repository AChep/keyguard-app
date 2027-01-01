#if os(iOS)
import Foundation
import KeyguardShared
import XCTest
@testable import KeyguardUI

final class ShareListPreparationTests: XCTestCase {
    func testSearchPreservesCatalogOffsetsAndLocale() async throws {
        let rows = [
            row("Payroll", "Personal", 0),
            row("Payroll", "Work", 1),
            row("İstanbul", "Travel", 2),
        ]
        let index = WebPickerIndex(rows)
        let english = Locale(identifier: "en_US")
        let byTitle = try await index.matches(.init("  PaYrOlL\n", locale: english))
        let byAccount = try await index.matches(.init("work", locale: english))
        let turkish = try await index.matches(.init("istanbul", locale: Locale(identifier: "tr_TR")))
        XCTAssertEqual(byTitle, [0, 1])
        XCTAssertEqual(byAccount, [1])
        XCTAssertEqual(turkish, [2])
        XCTAssertEqual(rows[byAccount[0]].index, "1")
    }

    func testCancelledSearchDoesNotReturnAnOldSelection() async {
        let index = WebPickerIndex([row("Payroll", "Work", 0)])
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await index.matches(.init("pay", locale: .current))
        }
        do {
            _ = try await task.value
            XCTFail("Cancelled search returned rows")
        } catch {
            XCTAssertTrue(error is CancellationError)
        }
    }

    func testScopeOrderingPreservesOriginalIdsAndEqualTitleOrder() async throws {
        let entries = ["Zulu", "alpha", "Alpha", "Beta"].enumerated().map { index, title in
            PhoneScopeLogin(
                PhoneShareLogin(
                    id: String(index), title: title, accountId: "work", account: "Work",
                    matches: index == 0, suggested: false))
        }
        let sorted = try await PhoneScopeLogin.sorted(entries, locale: Locale(identifier: "en_US"))
        XCTAssertEqual(sorted.map(\.id), ["1", "2", "3", "0"])
    }

    private func row(_ label: String, _ detail: String, _ index: Int) -> WebShareRow {
        WebShareRow(
            index: String(index), label: label, labelPreview: nil, detail: detail, sizeLabel: nil,
            typeIcon: "Login", icon: nil)
    }
}
#endif
