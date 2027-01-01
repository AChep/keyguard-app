import SwiftUI

/// A QR code on a white card, so that cameras read it in both themes. Renders only
/// when the payload changes, independently of live updates of the screen.
struct QRCodeCard: View {
    static let defaultSize: CGFloat = 200
    static let inset: CGFloat = 12

    let text: String
    /// The side of the code, without the card around it.
    var size: CGFloat = defaultSize
    @Environment(\.displayScale) private var displayScale
    @State private var renderedText: String?
    @State private var image: CGImage?

    var body: some View {
        ZStack {
            if renderedText == text, let image {
                Image(decorative: image, scale: 1)
                    .resizable()
                    .interpolation(.none)
                    .scaledToFit()
                    .padding(Self.inset)
                    .background(.white, in: RoundedRectangle(cornerRadius: 12))
                    .overlay {
                        RoundedRectangle(cornerRadius: 12)
                            .strokeBorder(Color(platform: .platformSeparator), lineWidth: 1)
                    }
                    .accessibilityElement()
                    .accessibilityLabel(L10n.barcodetypeTitle)
            } else {
                ProgressView()
            }
        }
        .frame(width: size + 2 * Self.inset, height: size + 2 * Self.inset)
        .task(id: text) { await render() }
    }

    @MainActor
    private func render() async {
        guard renderedText != text else { return }
        let payload = text
        let scale = displayScale
        let worker = Task.detached(priority: .userInitiated) {
            guard !Task.isCancelled else { return nil as CGImage? }
            return BarcodeRenderer.image(data: payload, format: "QR_CODE", displayScale: scale)
        }
        let result = await withTaskCancellationHandler {
            await worker.value
        } onCancel: {
            worker.cancel()
        }
        guard !Task.isCancelled else { return }
        renderedText = payload
        image = result
    }
}

struct ConcealedQRCodeCard: View {
    let onReveal: () -> Void

    private static let pattern = Bundle.module.path(forResource: "qr_placeholder", ofType: "png")
        .flatMap { PlatformImage(contentsOfFile: $0) }
        .map { Image(platform: $0) }

    var body: some View {
        let side = QRCodeCard.defaultSize + 2 * QRCodeCard.inset
        Button(action: onReveal) {
            VStack(spacing: 4) {
                Image(systemName: "eye")
                    .font(.title2)
                    .foregroundStyle(.tint)
                    .accessibilityHidden(true)
                Text(L10n.vaultViewRevealWifiQrAction)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(12)
            .background(.background, in: RoundedRectangle(cornerRadius: 16))
            .padding(12)
            .frame(width: side)
            .frame(minHeight: side)
            .background {
                if let pattern = Self.pattern {
                    pattern
                        .renderingMode(.template)
                        .resizable()
                        .scaledToFit()
                        .foregroundStyle(.primary.opacity(0.52))
                        .accessibilityHidden(true)
                }
            }
            .background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
