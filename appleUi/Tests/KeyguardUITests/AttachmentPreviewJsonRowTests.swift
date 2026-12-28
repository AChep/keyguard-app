#if os(macOS) && DEBUG
import SwiftUI
import XCTest
import KeyguardShared
@testable import KeyguardUI

@MainActor
final class AttachmentPreviewJsonRowTests: XCTestCase {
    func testLongRowsStayWithinNarrowWidth() {
        let row = AttachmentPreviewJsonRowsFixtures.longRow
        for size in [DynamicTypeSize.large, .accessibility3] {
            let host = NSHostingController(
                rootView: AttachmentPreviewJsonRow(row: row, expanded: false, toggle: {}, copy: {})
                    .dynamicTypeSize(size)
            )
            let narrow = host.sizeThatFits(in: CGSize(width: 220, height: 10_000))
            let wide = host.sizeThatFits(in: CGSize(width: 10_000, height: 10_000))
            XCTAssertLessThanOrEqual(narrow.width, 220.5)
            // It wraps there.
            XCTAssertGreaterThan(narrow.height, wide.height)
        }
    }

    func testContainerAnnouncesKeyTypeAndExpansionState() {
        let row = AttachmentPreviewJsonRowsFixtures.row("container", key: "account", type: .object, count: 2)
        let text = AttachmentPreviewJsonRowText(row: row)
        XCTAssertTrue(text.accessibilityLabel.contains("account"))
        XCTAssertTrue(text.accessibilityLabel.contains(L10n.attachmentPreviewJsonObject))
        XCTAssertEqual(text.accessibilityValue(expanded: false), L10n.attachmentPreviewJsonCollapsed)
        XCTAssertEqual(text.accessibilityValue(expanded: true), L10n.attachmentPreviewJsonExpanded)
    }

    func testCopyTitleIsNamedByValueKind() {
        let fixtures = AttachmentPreviewJsonRowsFixtures.self
        let cases = [
            (fixtures.row("string", key: "token", type: .string, value: "\"a\""), L10n.copyValue),
            (fixtures.row("object", key: "account", type: .object, count: 2), L10n.copyJson),
            (fixtures.row("empty", key: "metadata", type: .array), L10n.copyJson),
        ]
        for (row, title) in cases {
            XCTAssertEqual(AttachmentPreviewJsonRowText(row: row).copyTitle, title, row.key)
        }
    }

    func testDeepRowsAnnounceTheirParentPath() {
        let row = AttachmentPreviewJsonRowsFixtures.longRow
        XCTAssertTrue(AttachmentPreviewJsonRowText(row: row).accessibilityLabel.hasSuffix(", " + row.parentPath))
    }
}
#endif
