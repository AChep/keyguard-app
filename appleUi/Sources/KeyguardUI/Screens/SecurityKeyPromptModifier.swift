#if os(macOS)
import SwiftUI

/// Keep the unlock form mounted while a touch is pending, including in non-activating panels.
struct SecurityKeyPromptModifier: ViewModifier {
    @Environment(VaultSessionModel.self) private var authModel

    func body(content: Content) -> some View {
        let fido2 = authModel.status == .locked && authModel.fido2Phase != .hidden
        let waiting = fido2 || authModel.waitingForYubiKey
        content
            .disabled(waiting)
            .accessibilityHidden(waiting)
            .overlay {
                if waiting {
                    Group {
                        if fido2 {
                            Fido2PromptView()
                        } else {
                            VStack(spacing: 16) {
                                Text(L10n.unlockYubikeyTitle).font(.headline)
                                Text(L10n.yubikeyUsbTouchTheGoldSensorNote)
                                Button(L10n.cancel, role: .cancel) { authModel.cancelYubiKeyPrompt() }
                                    .keyboardShortcut(.cancelAction)
                            }
                            .multilineTextAlignment(.center)
                            .padding(24)
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(.regularMaterial)
                }
            }
    }
}
#endif
