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

    func testRowsRenderAtNarrowWidths() async throws {
        for accessible in [false, true] {
            let size = CGSize(width: accessible ? 390 : 320, height: 900)
            let host = NSHostingView(
                rootView: AttachmentPreviewJsonRowsPreview()
                    .dynamicTypeSize(accessible ? .accessibility3 : .large)
                    .frame(width: size.width, height: size.height)
            )
            let window = showInWindow(host, size: size)
            await settle(host)
            let bitmap = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
            host.cacheDisplay(in: host.bounds, to: bitmap)
            let image = NSImage(cgImage: try XCTUnwrap(bitmap.cgImage), size: size)
            let attachment = XCTAttachment(image: image)
            let name = accessible ? "json-rows-accessible" : "json-rows-narrow"
            attachment.name = name
            attachment.lifetime = .keepAlways
            add(attachment)
            if let directory = ProcessInfo.processInfo.environment["KEYGUARD_JSON_SNAPSHOTS"] {
                let url = URL(fileURLWithPath: directory, isDirectory: true)
                try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
                try XCTUnwrap(bitmap.representation(using: .png, properties: [:]))
                    .write(to: url.appendingPathComponent(name).appendingPathExtension("png"))
            }
            window.close()
        }
    }

    private func showInWindow(_ host: NSView, size: CGSize = CGSize(width: 320, height: 160)) -> NSWindow {
        let window = NSWindow(
            contentRect: CGRect(origin: .zero, size: size),
            styleMask: [.titled], backing: .buffered, defer: false
        )
        window.isReleasedWhenClosed = false
        window.contentView = host
        return window
    }

    private func settle(_ view: NSView) async {
        view.layoutSubtreeIfNeeded()
        try? await Task.sleep(for: .milliseconds(40))
        view.layoutSubtreeIfNeeded()
    }
}
#endif
