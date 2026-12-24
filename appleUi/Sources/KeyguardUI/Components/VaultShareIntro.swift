#if os(iOS)
import SwiftUI

struct ShareIntroHeader: View {
    let title: String
    let detail: String

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.headline).accessibilityAddTraits(.isHeader)
            Text(detail).font(.subheadline).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .multilineTextAlignment(.leading)
    }
}

struct ShareIntro<Header: View>: View {
    let steps: [(title: String, detail: String)]
    let infoText: String
    var warning: String?
    let scanned: Bool
    let scan: () -> Void
    @ViewBuilder var header: () -> Header

    var body: some View {
        SharePage {
            header()
            ForEach(steps.indices, id: \.self) { index in
                step(index + 1, steps[index].title, steps[index].detail)
            }
            ShareInfoNote(title: L10n.vaultShareEncryptionTitle, text: infoText)
        }
        .shareFooter {
            VStack(spacing: 10) {
                if let warning { ShareBarWarning(text: warning) }
                ShareButton(
                    title: scanned ? L10n.continue : L10n.scanqrTitle,
                    systemImage: scanned ? nil : "qrcode.viewfinder", action: scan)
            }
        }
    }

    private func step(_ number: Int, _ title: String, _ detail: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Text(number, format: .number)
                .font(.headline)
                .foregroundStyle(.tint)
                .frame(minWidth: 34, minHeight: 34)
                .background(.tint.opacity(0.12), in: Circle())
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.headline)
                Text(detail).font(.subheadline).foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

#endif
