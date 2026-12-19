import SwiftUI

struct EditorSaveButton: View {
    let isDefault: Bool
    let action: () -> Void

    var body: some View {
        Button(L10n.save, action: action)
            .keyboardShortcut(isDefault ? .defaultAction : nil)
            .help("\(L10n.save) (⌘S)")
            .background {
                // Each SwiftUI button has one shortcut. Keep the sheet's default Return action.
                ZStack {
                    ForEach([KeyEquivalent("s"), .return], id: \.character) { key in
                        Button(L10n.save, action: action)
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
