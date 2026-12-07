import AppKit
import SafariServices

/// Answers `browser.runtime.sendNativeMessage` of the web extension, which Safari
/// routes to the app extension that contains it. The extension side is
/// `browserExtension/src/lib/native/appex.ts`.
///
/// - `{ "command": "copy", "text": "…" }` writes the text to the general
///   pasteboard, marked concealed so that clipboard managers skip it.
/// - `{ "command": "showPopover" }` opens the toolbar popover of the active window.
///
/// Each answers `{ "ok": true }`, or `{ "ok": false, "error": "<code>" }`.
final class SafariWebExtensionHandler: NSObject, NSExtensionRequestHandling {
    func beginRequest(with context: NSExtensionContext) {
        let request = Request(context: context)
        let message = (context.inputItems.first as? NSExtensionItem)?.userInfo?[SFExtensionMessageKey]
        let fields = message as? [String: Any]
        switch fields?["command"] as? String {
        case "copy":
            guard let text = fields?["text"] as? String else {
                request.complete(error: "invalid_message")
                return
            }
            DispatchQueue.main.async {
                request.complete(error: Self.copy(text) ? nil : "pasteboard_failed")
            }
        case "showPopover":
            SFSafariApplication.getActiveWindow { window in
                guard let window else {
                    request.complete(error: "no_active_window")
                    return
                }
                window.getToolbarItem { toolbarItem in
                    guard let toolbarItem else {
                        request.complete(error: "no_toolbar_item")
                        return
                    }
                    toolbarItem.showPopover()
                    request.complete(error: nil)
                }
            }
        default:
            request.complete(error: "unknown_command")
        }
    }

    /// The marker type of https://nspasteboard.org for passwords and other secrets.
    private static let concealedType = NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType")

    /// Replaces the pasteboard with [text] as a plain string, plus the concealed marker.
    @MainActor
    private static func copy(_ text: String) -> Bool {
        let item = NSPasteboardItem()
        guard item.setString(text, forType: .string), item.setData(Data(), forType: concealedType) else {
            return false
        }
        let pasteboard = NSPasteboard.general
        pasteboard.clearContents()
        return pasteboard.writeObjects([item])
    }
}

/// One request, answered once from whichever queue finishes it.
/// `NSExtensionContext` is not `Sendable`, but nothing else touches it meanwhile.
private struct Request: @unchecked Sendable {
    let context: NSExtensionContext

    /// Answers `{ ok: true }` without [error], otherwise `{ ok: false, error }`.
    func complete(error: String?) {
        let body: [String: Any] = error.map { ["ok": false, "error": $0] } ?? ["ok": true]
        let response = NSExtensionItem()
        response.userInfo = [SFExtensionMessageKey: body]
        context.completeRequest(returningItems: [response], completionHandler: nil)
    }
}
