import AppKit
import SafariServices

/// Stands in for Keyguard.app when the extension runs from Xcode. Launching it
/// registers the embedded extension with Safari; it then opens the extension's
/// page in Safari's settings and quits. Release builds embed the extension in the
/// JVM app instead and never ship this app.
@main
enum KeyguardSafariHost {
    static func main() {
        let identifier = (Bundle.main.bundleIdentifier ?? "") + ".safari"
        SFSafariApplication.showPreferencesForExtension(withIdentifier: identifier) { _ in
            DispatchQueue.main.async {
                NSApplication.shared.terminate(nil)
            }
        }
        NSApplication.shared.run()
    }
}
