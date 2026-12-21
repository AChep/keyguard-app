#if os(iOS)
import KeyguardShared
import SwiftUI

struct BrowserShareResult: View {
    let title: String
    var detail: String?
    var outcome: ShareResult.Outcome = .ended
    var receipt: WebShareReceipt?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var remaining: Int?
    @State private var closing = false

    var body: some View {
        ShareStatus(systemImage: outcome.symbol, color: outcome.color, title: title, detail: detail) {
            if let receipt {
                WebReceiptDetails(fields: Int(receipt.fields), files: Int(receipt.files), size: receipt.size)
            }
        }
        .shareFooter {
            VStack(spacing: 8) {
                if let receipt {
                    let seconds = remaining ?? Int(receipt.closeAfterSeconds)
                    let clock = String(format: "%d:%02d", seconds / 60, seconds % 60)
                    Text(L10n.webShareClosingIn(clock))
                        .font(.footnote.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                ShareButton(title: L10n.done, action: close)
            }
        }
        .task(id: phase) {
            guard let receipt, phase == .active else { return }
            for second in (1...Int(receipt.closeAfterSeconds)).reversed() {
                remaining = second
                do {
                    try await Task.sleep(for: .seconds(1))
                } catch {
                    return
                }
            }
            guard !Task.isCancelled else { return }
            close()
        }
    }

    private func close() {
        guard !closing else { return }
        closing = true
        dismiss()
    }
}

struct WebReceiptDetails: View {
    let fields: Int
    let files: Int
    let size: String

    var body: some View {
        VStack(spacing: 8) {
            Text(
                L10n.webShareSelectionSummary(
                    L10n.webShareFieldsCountPlural(fields), L10n.webShareAttachmentsCountPlural(files)))
            Text(L10n.webShareDataSent(size))
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .fixedSize(horizontal: false, vertical: true)
    }
}
#endif
