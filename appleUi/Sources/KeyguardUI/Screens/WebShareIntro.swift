#if os(iOS)
import KeyguardShared
import SwiftUI

struct WebItemAvatar: View {
    let icon: WebShareIcon?
    let type: String?
    let size: CGFloat
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        FaviconView(
            iconKey: icon?.key,
            placeholder: icon?.initials,
            fallbackSymbol: vaultItemTypeSymbol(type ?? ""),
            size: size,
            accent: icon.flatMap { vaultAccentColor(scheme == .dark ? $0.accentDarkArgb : $0.accentLightArgb) }
        )
    }
}

struct WebItemIdentity: View {
    let state: WebShareSnapshot

    var body: some View {
        HStack(spacing: 12) {
            WebItemAvatar(icon: state.icon, type: state.typeIcon, size: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: state.title.isEmpty ? L10n.emptyValue : state.title).font(.headline)
                if let account = state.account, !account.isEmpty {
                    Text(verbatim: account).font(.subheadline).foregroundStyle(.secondary)
                }
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

struct WebShareIntro: View {
    let item: WebShareSnapshot?
    let scanned: Bool
    let scan: () -> Void

    var body: some View {
        ShareIntro(
            steps: [
                (
                    "qrcode", scanned ? L10n.itemShareCheckDeviceStepTitle : L10n.itemShareScanStepTitle,
                    scanned
                        ? L10n.scanqrConfirmItemShareText(L10n.isolatedWebShareAddress)
                        : L10n.itemShareScanText(
                            L10n.homeVaultLabel, L10n.more, L10n.itemReceiveAction, L10n.isolatedWebShareAddress)
                ),
                (
                    "checkmark.shield", L10n.vaultShareVerifyStepTitle,
                    scanned ? L10n.itemShareScannedVerifyStepText : L10n.itemShareVerifyStepText
                ),
                (
                    "paperplane", L10n.webShareSendStepTitle,
                    item == nil
                        ? L10n.webShareSendStepText(L10n.webShareSendButton)
                        : L10n.webShareSelectedStepText(L10n.webShareSendButton)
                ),
            ],
            infoText: L10n.itemShareEncryptionText,
            warning: L10n.itemShareScanWarning,
            scanned: scanned, scan: scan
        ) {
            ShareIntroHeader(title: L10n.itemShareScanTitle, detail: item == nil ? L10n.itemShareDescription : nil)
            if let item { WebItemIdentity(state: item) }
        }
    }
}

#Preview("Send to another device") {
    WebShareIntro(item: nil, scanned: false, scan: {})
}
#endif
