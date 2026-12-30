#if os(iOS)
import SwiftUI
import KeyguardShared

/// One presentation owns the camera and its destination. Pairing is pushed in the vault
/// stack after dismissal so its app-password dialog has the usual presentation context.
struct VaultScannerView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var result: VaultQrResult?
    let pair: (VaultQrResult) -> Void

    #if DEBUG
    private let scanner = VaultQrScanner(webSharing: true)
    #else
    private let scanner = VaultQrScanner(webSharing: false)
    #endif

    var body: some View {
        if let result {
            switch result.kind {
            case "BROWSER":
                PhoneShareView(initial: result)
            #if DEBUG
            case "WEB":
                WebShareView(itemId: nil, initial: result)
            #endif
            case "AUTHENTICATOR", "MIGRATION":
                ScannedAuthenticatorView(result: result)
            case "PAIR":
                ProgressView()
            case "PASSKEY":
                notice(L10n.scanqrIosPasskeyCameraNote, retry: false)
            default:
                notice(L10n.scanqrUnsupportedError)
            }
        } else {
            QRScannerView(
                onImage: { read($0 ?? "", live: false) },
                dismissOnScan: false,
                guide: VaultScanGuide(actions: scanner.actions)
            ) {
                read($0, live: true)
            }
        }
    }

    private func notice(_ message: String, retry: Bool = true) -> some View {
        NavigationStack {
            ContentUnavailableView {
                Label(L10n.scanqrTitle, systemImage: "qrcode.viewfinder")
            } description: {
                Text(message)
            } actions: {
                if retry {
                    Button(L10n.retry) { result = nil }
                        .buttonStyle(.borderedProminent)
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(L10n.close) { dismiss() }
                }
            }
        }
    }

    private func read(_ text: String, live: Bool) {
        guard result == nil else { return }
        let code = scanner.read(text: text, live: live)
        result = code
        if code.kind == "PAIR" {
            pair(code)
            dismiss()
        } else if code.kind == "PASSKEY" {
            _ = code.take()
        }
    }
}

/// These cards describe automatic routing. Scanning never requires choosing a mode.
struct VaultScanGuide: View {
    let actions: [String]
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(L10n.scanqrSupportedTitle)
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
            LazyVGrid(
                columns: dynamicTypeSize.isAccessibilitySize
                    ? [GridItem(.flexible())] : [GridItem(.adaptive(minimum: 154), spacing: 8)],
                spacing: 8
            ) {
                ForEach(actions, id: \.self) { action in
                    card(action)
                }
            }
            Text(L10n.scanqrFileSupportNote)
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
        .fixedSize(horizontal: false, vertical: true)
        .padding(16)
    }

    @ViewBuilder
    private func card(_ action: String) -> some View {
        switch action {
        case "PASSKEY": tile("person.badge.key", L10n.passkeys, L10n.scanqrIosPasskeyCameraNote)
        case "BROWSER": tile("macwindow", L10n.phoneShareTitle, L10n.scanqrBrowserText)
        case "WEB": tile("paperplane", L10n.itemShareTitle, L10n.itemShareDescription)
        case "PAIR": tile("link", L10n.appLinkLinkDeviceTitle, L10n.scanqrLinkText)
        case "AUTHENTICATOR": tile("timer", L10n.scanqrAuthenticatorTitle, L10n.scanqrAuthenticatorText)
        case "MIGRATION":
            tile("square.and.arrow.down", L10n.importSourceGoogleAuthenticatorTitle, L10n.scanqrMigrationText)
        default: EmptyView()
        }
    }

    private func tile(_ symbol: String, _ title: String, _ text: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Image(systemName: symbol)
                .font(.title3)
                .foregroundStyle(.tint)
                .accessibilityHidden(true)
                .padding(.bottom, 6)
            Text(title).font(.subheadline.bold())
            Text(text).font(.footnote).foregroundStyle(.secondary)
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(12)
        .background(Color(uiColor: .secondarySystemBackground), in: RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .combine)
    }
}
#endif
