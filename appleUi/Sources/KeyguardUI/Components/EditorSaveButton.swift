import SwiftUI

struct EditorSaveButton: View {
    let isDefault: Bool
    /// Replaces the button with a spinner while a write is in progress.
    var saving: Bool = false
    var title: String = L10n.save
    let action: () -> Void

    @ViewBuilder
    var body: some View {
        if saving {
            ProgressView()
                .controlSize(.small)
                .accessibilityLabel(L10n.editorSaving)
        } else {
            button
        }
    }

    private var button: some View {
        Button(title, action: action)
            .keyboardShortcut(isDefault ? .defaultAction : nil)
            .help("\(title) (⌘S)")
            .background {
                // Each SwiftUI button has one shortcut. Keep the sheet's default Return action.
                ZStack {
                    ForEach([KeyEquivalent("s"), .return], id: \.character) { key in
                        Button(title, action: action)
                            .keyboardShortcut(key, modifiers: .command)
                    }
                }
                .frame(width: 0, height: 0)
                .opacity(0)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
    }
}
