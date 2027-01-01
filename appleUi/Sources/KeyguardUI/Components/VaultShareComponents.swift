import KeyguardShared
import SwiftUI

#if os(iOS)
extension ScenePhase {
    // Face ID and Touch ID can temporarily make the scene inactive.
    func endsVaultShare(verifying: Bool) -> Bool {
        self != .active && !(self == .inactive && verifying)
    }
}

#endif

extension Locale.Language {
    /// Addresses and shared values can wrap, but a hyphen added at a line break
    /// would look like part of the value. “zxx” marks text with no linguistic content.
    static let nonLinguistic = Locale.Language(identifier: "zxx")
}

/// Guidance uses the same gutter for the setup steps, encryption note and transfer limits.
struct ShareInfoNote: View {
    let title: String
    let text: String
    var systemImage = "info.circle"
    var subtle = true
    @ScaledMetric(relativeTo: .body) private var tileSize = 36.0

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: systemImage)
                .font(.body.weight(.medium))
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .foregroundStyle(subtle ? Color.secondary : Color.accentColor)
                .frame(width: min(tileSize, 44), height: min(tileSize, 44))
                .background(
                    (subtle ? Color.secondary : Color.accentColor).opacity(0.12), in: RoundedRectangle(cornerRadius: 12)
                )
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.headline)
                Text(text).font(.subheadline).foregroundStyle(.wizardDetail)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
        .multilineTextAlignment(.leading)
        .accessibilityElement(children: .combine)
    }
}

struct ShareWarning: View {
    let text: String
    @ScaledMetric(relativeTo: .subheadline) private var tileSize = 28.0

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: "exclamationmark.triangle")
                .font(.subheadline.weight(.medium))
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .frame(width: min(tileSize, 40), height: min(tileSize, 40))
                .background(.orange.opacity(0.22), in: RoundedRectangle(cornerRadius: 10))
                .accessibilityLabel(L10n.warning)
            Text(text).font(.subheadline.weight(.semibold))
                .frame(minHeight: min(tileSize, 40))
        }
        .foregroundStyle(.primary)
        .multilineTextAlignment(.leading)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

/// A short step, laid out as the pairing screen lays out its steps.
struct SharePage<Content: View>: View {
    var centered = false
    @Environment(\.compactWizardLayout) private var compact
    @ViewBuilder var content: () -> Content

    var body: some View {
        ScrollView {
            VStack(spacing: compact ? 16 : 24) { content() }
                .multilineTextAlignment(.center)
                .frame(maxWidth: 480)
                .padding(.horizontal, 24)
                .padding(.vertical, 16)
                .frame(maxWidth: .infinity)
        }
        #if os(iOS)
        .defaultScrollAnchor(centered ? .center : nil, for: .alignment)
        #endif
        .scrollBounceBehavior(.basedOnSize)
    }
}

/// Consent actions have no default keyboard shortcut.
struct ShareButton: View {
    let title: String
    var systemImage: String?
    let action: () -> Void

    var body: some View {
        WizardPrimaryButton(defaultAction: false, action: action) {
            Group {
                if let systemImage {
                    // A List can tint a Label’s icon independently of its prominent button.
                    HStack(spacing: 8) {
                        Image(systemName: systemImage).accessibilityHidden(true)
                        Text(title)
                    }
                } else {
                    Text(title)
                }
            }
        }
    }
}

/// The time left, as the pairing shows the time left of its code.
struct ShareCountdown: View {
    let seconds: Int

    var body: some View {
        if seconds > 0 {
            let clock = String(format: "%d:%02d", seconds / 60, seconds % 60)
            Label(L10n.vaultShareTimeRemaining(clock), systemImage: "timer")
                .font(.callout.monospacedDigit())
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(.quaternary.opacity(0.6), in: Capsule())
        }
    }
}

/// The symbol of a status, on a tile as the wizard headers show theirs.
private struct ShareStatusIcon: View {
    let systemImage: String
    var color: Color = .accentColor

    @ScaledMetric(relativeTo: .title) private var size = 64

    var body: some View {
        Image(systemName: systemImage)
            .font(.title)
            .foregroundStyle(color)
            .frame(width: min(size, 96), height: min(size, 96))
            .background(color.opacity(0.12), in: RoundedRectangle(cornerRadius: 18))
            .accessibilityHidden(true)
    }
}

/// A step that waits or reports: the status icon, its title and its detail.
struct ShareStatus<Accessory: View>: View {
    /// Shows a progress indicator while `nil`.
    let systemImage: String?
    var color: Color = .accentColor
    let title: String
    var detail: String?
    @ViewBuilder var accessory: () -> Accessory

    var body: some View {
        SharePage(centered: true) {
            if let systemImage {
                ShareStatusIcon(systemImage: systemImage, color: color)
            } else {
                ProgressView().controlSize(.large)
            }
            VStack(spacing: 8) {
                WizardHeading(title: title)
                if let detail {
                    Text(detail)
                        .foregroundStyle(.wizardDetail)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            accessory()
        }
    }
}

extension ShareStatus where Accessory == EmptyView {
    init(systemImage: String?, color: Color = .accentColor, title: String, detail: String? = nil) {
        self.init(systemImage: systemImage, color: color, title: title, detail: detail) {
            EmptyView()
        }
    }
}

struct ShareVerificationHeader: View {
    let prompt: String
    var confirming = false
    @Environment(\.compactWizardLayout) private var compact

    var body: some View {
        if !compact {
            PairingStageView(phase: confirming ? .verify : .showCode, height: 112)
        }
        VStack(spacing: 8) {
            Text(L10n.vaultShareVerifyStepTitle).font(.title2.bold()).accessibilityAddTraits(.isHeader)
            Text(prompt)
                .fixedSize(horizontal: false, vertical: true)
                .onChange(of: prompt, initial: true) { _, text in
                    AccessibilityNotification.Announcement(text).post()
                }
        }
    }
}

struct ShareTransfer: View {
    let progress: Int
    let sending: Bool
    var seconds = 0
    @Environment(\.compactWizardLayout) private var compact

    var body: some View {
        let waiting = sending && progress >= 100
        SharePage(centered: true) {
            if !compact {
                PairingStageView(phase: .transferring, sending: sending, height: 112)
            }
            VStack(spacing: 16) {
                if waiting {
                    WizardHeading(title: L10n.webShareWaitingForReceipt)
                    ProgressView().progressViewStyle(.circular)
                } else {
                    let percent = (Double(progress) / 100).formatted(.percent)
                    Text(sending ? L10n.webShareSendingTitle(percent) : L10n.itemReceiveProgressTitle(percent))
                        .font(.title2.bold().monospacedDigit())
                        .accessibilityAddTraits(.isHeader)
                    ProgressView(value: Double(progress), total: 100)
                }
                Text(L10n.webShareKeepOpenNote).font(.callout).foregroundStyle(.wizardDetail)
                ShareCountdown(seconds: seconds)
            }
        }
    }
}

#if os(iOS)
/// Keep the destination check and the action together. If the controls would hide
/// the rows, let both scroll at the end of the same list.
struct ShareReviewList<Rows: View, Actions: View>: View {
    var showsActions = true
    @ViewBuilder let rows: () -> Rows
    @ViewBuilder let actions: () -> Actions
    @ScaledMetric(relativeTo: .body) private var minimumBody = 90.0
    @State private var actionHeight: CGFloat = 0

    var body: some View {
        GeometryReader { area in
            let pinned = actionHeight + 2 * WizardFooterLayout.padding + minimumBody <= area.size.height
            List {
                rows()
                if showsActions && !pinned {
                    controls
                        .listRowInsets(EdgeInsets(top: 12, leading: 0, bottom: 12, trailing: 0))
                        .listRowBackground(Color.clear)
                }
            }
            .wizardFooter(isVisible: showsActions && pinned) { controls }
        }
    }

    private var controls: some View {
        actions()
            .frame(maxWidth: WizardFooterLayout.maximumWidth)
            .fixedSize(horizontal: false, vertical: true)
            .onGeometryChange(for: CGFloat.self) {
                $0.size.height
            } action: {
                actionHeight = $0
            }
            .frame(maxWidth: .infinity)
    }
}

/// Consent stays explicit. Only offer approval after the other side has accepted the code.
struct ShareVerification: View {
    let title: String
    let digits: String
    var seconds = 0
    let confirm: (() -> Void)?
    let cancel: () -> Void

    var body: some View {
        SharePage(centered: true) {
            ShareVerificationHeader(prompt: title, confirming: confirm != nil)
            KeyguardPairingSasDigits(sas: digits, animate: false)
                .environment(\.layoutDirection, .leftToRight)
            ShareCountdown(seconds: seconds)
            Text(L10n.vaultSharePasswordSafetyNote).font(.callout).foregroundStyle(.wizardDetail)
        }
        .wizardFooter(isVisible: confirm != nil) {
            if let confirm {
                ShareDecision(
                    decline: L10n.vaultShareCancelButton, onDecline: cancel,
                    approve: L10n.vaultShareConfirmButton, onApprove: confirm)
            }
        }
    }
}

#endif

/// How a session ended.
enum ShareOutcome: CaseIterable {
    case ended, canceled, cleared, empty, received, failed, uncertain

    var symbol: String {
        switch self {
        case .ended: "key.slash"
        case .canceled: "xmark.circle"
        case .cleared: "trash"
        case .empty: "person.crop.circle.badge.xmark"
        case .received: "checkmark.circle"
        case .failed: "xmark.octagon"
        case .uncertain: "exclamationmark.triangle"
        }
    }

    var color: Color {
        switch self {
        case .ended, .canceled, .cleared, .empty: .secondary
        case .received: .green
        case .failed: .red
        case .uncertain: .orange
        }
    }
}

#if os(iOS)
struct ShareResult: View {
    let title: String
    var detail: String?
    let outcome: ShareOutcome
    var receipt: WebShareReceipt?
    @Environment(\.dismiss) private var dismiss
    @State private var closing = false

    var body: some View {
        ShareStatus(systemImage: outcome.symbol, color: outcome.color, title: title, detail: detail) {
            if let receipt {
                WebReceiptDetails(fields: Int(receipt.fields), files: Int(receipt.files), size: receipt.size)
            }
        }
        .wizardFooter {
            VStack(spacing: 8) {
                if let receipt {
                    WebReceiptCountdown(seconds: Int(receipt.closeAfterSeconds), onClose: close)
                }
                ShareButton(title: L10n.done, action: close)
            }
        }
    }

    private func close() {
        guard !closing else { return }
        closing = true
        dismiss()
    }
}

/// A row of a grouped list: an optional symbol, a title and its detail, and a check mark
/// while it is selectable.
struct ShareRowLabel: View {
    let title: String
    let detail: String
    var systemImage: String?
    var selected: Bool?
    var field = false

    var body: some View {
        HStack(spacing: 12) {
            if let systemImage {
                Image(systemName: systemImage)
                    .font(.title3)
                    .foregroundStyle(.tint)
                    .frame(width: 28)
                    .accessibilityHidden(true)
            }
            if field {
                ShareFieldLabel(label: title) {
                    Text(verbatim: detail.isEmpty ? L10n.emptyValue : detail)
                        .typesettingLanguage(.nonLinguistic)
                        .font(.body.monospaced())
                }
            } else {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: title).foregroundStyle(.primary)
                    if !detail.isEmpty {
                        Text(verbatim: detail).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            if let selected {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                    .accessibilityHidden(true)
            }
        }
        .touchTarget()
        .contentShape(Rectangle())
    }
}

#endif

struct ShareFieldLabel<Value: View>: View {
    let label: String
    @ViewBuilder var value: () -> Value

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(verbatim: label.allSatisfy(\.isWhitespace) ? L10n.customField : label)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(.secondary)
                .lineLimit(6)
            value()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .multilineTextAlignment(.leading)
    }
}

/// Prefer a horizontal pair only when both natural button labels fit.
struct ShareDecision: View {
    let decline: String
    let onDecline: () -> Void
    let approve: String
    let onApprove: (() -> Void)?

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) { actions }
            VStack(spacing: 8) { actions }
        }
        .controlSize(.large)
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder private var actions: some View {
        Button(action: onDecline) {
            Text(decline).fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)
        Button {
            onApprove?()
        } label: {
            Text(approve).fixedSize(horizontal: false, vertical: true).frame(maxWidth: .infinity)
        }
        .buttonStyle(WizardPrimaryStyle())
        .disabled(onApprove == nil)
    }
}

#if os(iOS)
#Preview("Verify code") {
    ShareVerification(title: L10n.phoneShareConfirmTitle, digits: "025816", seconds: 92, confirm: {}, cancel: {})
}

#Preview("Delivery unconfirmed") {
    ShareResult(title: L10n.webShareUncertainTitle, detail: L10n.itemShareUncertainText, outcome: .uncertain)
}
#endif
