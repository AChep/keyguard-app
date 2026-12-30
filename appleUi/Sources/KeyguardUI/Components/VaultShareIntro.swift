#if os(iOS)
import SwiftUI

struct ShareIntroHeader: View {
    let title: String
    var detail: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
            if let detail { Text(detail).font(.body).foregroundStyle(.wizardDetail) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .multilineTextAlignment(.leading)
    }
}

struct ShareIntro<Header: View>: View {
    @Environment(\.compactWizardLayout) private var compact
    let steps: [(symbol: String, title: String, detail: String)]
    let infoText: String
    var warning: String?
    let scanned: Bool
    let scan: () -> Void
    @ViewBuilder var header: () -> Header

    var body: some View {
        SharePage {
            header()
            if let warning, compact { ShareWarning(text: warning) }
            ForEach(steps.indices, id: \.self) { index in
                let step = steps[index]
                ShareInfoNote(title: step.title, text: step.detail, systemImage: step.symbol, subtle: false)
            }
            ShareInfoNote(title: L10n.vaultShareEncryptionTitle, text: infoText, systemImage: "lock")
        }
        .wizardFooter {
            VStack(spacing: 10) {
                if let warning, !compact { ShareWarning(text: warning) }
                ShareButton(
                    title: scanned ? L10n.continue : L10n.scanqrTitle,
                    systemImage: scanned ? nil : "qrcode.viewfinder", action: scan)
            }
        }
    }
}

#endif
