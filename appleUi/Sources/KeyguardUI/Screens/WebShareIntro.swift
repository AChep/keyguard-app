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
        DetailIdentityHeader(title: state.title, subtitle: state.account) { size in
            WebItemAvatar(icon: state.icon, type: state.typeIcon, size: size)
        }
        .accessibilityElement(children: .combine)
        .accessibilityRemoveTraits(.isHeader)
    }
}

struct WebReviewWarning: View {
    let compact: Bool

    var body: some View {
        let address = L10n.webShareReviewWarning(L10n.isolatedWebShareAddress)
        if compact {
            ShareBarWarning(text: address)
        } else {
            ShareInfoNote(title: address, text: L10n.webShareCopyNote, warning: true)
        }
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
                    scanned ? L10n.webShareAddressStepTitle : L10n.webShareScanStepTitle,
                    scanned
                        ? L10n.scanqrConfirmWebText(L10n.isolatedWebShareAddress)
                        : L10n.webShareScanText(L10n.isolatedWebShareAddress)
                ),
                (
                    L10n.vaultShareVerifyStepTitle,
                    scanned ? L10n.webShareScannedVerifyStepText : L10n.webShareVerifyStepText
                ),
                (L10n.webShareSendStepTitle, item == nil ? L10n.webShareSendStepText : L10n.webShareSelectedStepText),
            ],
            infoText: L10n.webShareEncryptionText,
            scanned: scanned, scan: scan
        ) {
            if let item {
                WebItemIdentity(state: item)
            } else {
                ShareIntroHeader(title: L10n.webShareScanTitle, detail: L10n.webShareIntroText)
            }
        }
    }
}

#Preview("Send to web") {
    WebShareIntro(item: nil, scanned: false, scan: {})
}
#endif
