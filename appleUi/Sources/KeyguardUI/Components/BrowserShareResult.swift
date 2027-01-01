#if os(iOS)
import SwiftUI

/// Only a confirmed Send receipt can close a result automatically.
struct WebReceiptCountdown: View {
    let seconds: Int
    let onClose: () -> Void
    @Environment(\.scenePhase) private var phase
    @State private var remaining: Int?

    var body: some View {
        let left = remaining ?? seconds
        let clock = String(format: "%d:%02d", left / 60, left % 60)
        Text(L10n.webShareClosingIn(clock))
            .font(.footnote.monospacedDigit())
            .foregroundStyle(.secondary)
            .task(id: phase) {
                guard phase == .active else { return }
                for second in stride(from: seconds, to: 0, by: -1) {
                    remaining = second
                    do {
                        try await Task.sleep(for: .seconds(1))
                    } catch {
                        return
                    }
                }
                guard !Task.isCancelled else { return }
                onClose()
            }
    }
}

struct WebReceiptDetails: View {
    let fields: Int
    let files: Int
    let size: String

    var body: some View {
        VStack(spacing: 8) {
            Text(L10n.transferCounts(fields: fields, files: files))
            Text(L10n.webShareDataSent(size))
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .fixedSize(horizontal: false, vertical: true)
    }
}
#endif
