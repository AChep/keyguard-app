#if os(iOS)
import KeyguardShared
import SwiftUI

// The sharing sheets build on the pairing screens, the wizards and the access requests:
// short steps are a page like the pairing, list steps are a grouped list with the
// action pinned below it.

extension View {
    func shareFooter<Footer: View>(@ViewBuilder _ footer: () -> Footer) -> some View {
        wizardFooter(material: .thin, tint: Color(uiColor: .quaternarySystemFill), footer)
    }
}

extension ScenePhase {
    // Face ID and Touch ID can temporarily make the scene inactive.
    func endsVaultShare(verifying: Bool) -> Bool {
        self != .active && !(self == .inactive && verifying)
    }
}

extension EnvironmentValues {
    var compactShareLayout: Bool { dynamicTypeSize.isAccessibilitySize || verticalSizeClass == .compact }
}

struct ShareInfoNote: View {
    let title: String
    var text: String?
    var warning = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Image(systemName: warning ? "exclamationmark.triangle" : "info.circle")
                .foregroundStyle(warning ? DetailAlertAppearance(severity: .warning).color : .secondary)
                .accessibilityHidden(true)
            Text(title).font(.subheadline.weight(.semibold))
            if let text {
                Text(text).font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
        .multilineTextAlignment(.leading)
        .accessibilityElement(children: .combine)
    }
}

struct ShareBarWarning: View {
    let text: String

    var body: some View {
        Label {
            Text(text).font(.subheadline.weight(.semibold))
        } icon: {
            Image(systemName: "exclamationmark.triangle")
                .foregroundStyle(DetailAlertAppearance(severity: .warning).color)
        }
        .multilineTextAlignment(.leading)
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A short step, laid out as the pairing screen lays out its steps.
struct SharePage<Content: View>: View {
    var centered = false
    @ViewBuilder var content: () -> Content

    var body: some View {
        ScrollView {
            VStack(spacing: 24) { content() }
                .multilineTextAlignment(.center)
                .frame(maxWidth: 480)
                .padding(.horizontal, 24)
                .padding(.vertical, 16)
                .frame(maxWidth: .infinity)
        }
        .defaultScrollAnchor(centered ? .center : nil, for: .alignment)
        .scrollBounceBehavior(.basedOnSize)
    }
}

/// The title of a step, announced when it changes.
struct ShareHeading: View {
    let title: String

    var body: some View {
        Text(title)
            .font(.title2.bold())
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
            .onChange(of: title, initial: true) { _, text in
                AccessibilityNotification.Announcement(text).post()
            }
    }
}

/// A warning on a page, in the colors of the notes of the detail screens. Lists use
/// `DetailNoteRow` itself.
struct ShareWarning: View {
    let text: String

    var body: some View {
        let appearance = DetailAlertAppearance(severity: .warning)
        Label {
            Text(text)
                .font(.subheadline)
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: appearance.symbol)
                .foregroundStyle(appearance.color)
        }
        .accessibilityValue(appearance.accessibilityLabel)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .background(appearance.color.opacity(0.10), in: RoundedRectangle(cornerRadius: 12))
    }
}

/// The primary action of a step. Unlike `WizardPrimaryButton` it has no default keyboard
/// shortcut: consent always requires activating the button.
struct ShareButton: View {
    let title: String
    var systemImage: String?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Group {
                if let systemImage {
                    Label(title, systemImage: systemImage)
                } else {
                    Text(title)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 4)
        }
        .buttonStyle(.borderedProminent)
        .controlSize(.large)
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
    var centered = true
    @ViewBuilder var accessory: () -> Accessory

    var body: some View {
        SharePage(centered: centered) {
            if let systemImage {
                ShareStatusIcon(systemImage: systemImage, color: color)
                    .padding(.top, centered ? 0 : 24)
            } else {
                ProgressView().controlSize(.large)
            }
            VStack(spacing: 8) {
                ShareHeading(title: title)
                if let detail {
                    Text(detail)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            accessory()
        }
    }
}

extension ShareStatus where Accessory == EmptyView {
    init(systemImage: String?, color: Color = .accentColor, title: String, detail: String? = nil, centered: Bool = true)
    {
        self.init(systemImage: systemImage, color: color, title: title, detail: detail, centered: centered) {
            EmptyView()
        }
    }
}

/// The digits to type on the computer, laid out as the pairing compares its digits: the
/// question, the digits left to right, then the way out and the way on. Until the other
/// side accepted the code, the toolbar holds the way out.
struct ShareVerification: View {
    let title: String
    let digits: String
    var seconds = 0
    let confirm: (() -> Void)?
    let cancel: () -> Void

    var body: some View {
        SharePage {
            PairingStageView(phase: .verify, height: 136)
            VStack(spacing: 16) {
                Text(title)
                    .font(.headline)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                    .onChange(of: title, initial: true) { _, text in
                        AccessibilityNotification.Announcement(text).post()
                    }
                // The code reads the same in every language.
                KeyguardPairingSasDigits(sas: digits, animate: false)
                    .environment(\.layoutDirection, .leftToRight)
                ShareCountdown(seconds: seconds)
                Text(L10n.vaultSharePasswordSafetyNote)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                if let confirm {
                    HStack(spacing: 12) {
                        Button(role: .destructive, action: cancel) {
                            Text(L10n.vaultShareCancelButton)
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                        Button(action: confirm) {
                            Text(L10n.vaultShareConfirmButton)
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)
                        .layoutPriority(1)
                    }
                    .controlSize(.large)
                }
            }
        }
    }
}

/// How a session ended.
struct ShareResult: View {
    enum Outcome {
        case ended, received, failed, uncertain

        var symbol: String {
            switch self {
            case .ended: "info.circle"
            case .received: "checkmark.circle"
            case .failed: "xmark.octagon"
            case .uncertain: "exclamationmark.triangle"
            }
        }

        var color: Color {
            switch self {
            case .ended: .secondary
            case .received: .green
            case .failed: .red
            case .uncertain: .orange
            }
        }
    }

    let title: String
    var detail: String?
    var outcome: Outcome = .ended
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ShareStatus(systemImage: outcome.symbol, color: outcome.color, title: title, detail: detail, centered: false)
            .wizardFooter {
                ShareButton(title: L10n.done) { dismiss() }
            }
    }
}

/// A row of a grouped list: an optional symbol, a title and its detail, and a check mark
/// while it is selectable.
struct ShareRowLabel: View {
    let title: String
    let detail: String
    var systemImage: String?
    var selected: Bool?

    var body: some View {
        HStack(spacing: 12) {
            if let systemImage {
                Image(systemName: systemImage)
                    .font(.title3)
                    .foregroundStyle(.tint)
                    .frame(width: 28)
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: title).foregroundStyle(.primary)
                if !detail.isEmpty {
                    Text(verbatim: detail).font(.subheadline).foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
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

/// The way out of a decision above its way on, as the access requests stack them.
struct ShareDecision: View {
    let decline: String
    let onDecline: () -> Void
    let approve: String
    /// Disabled while `nil`.
    let onApprove: (() -> Void)?

    var body: some View {
        VStack(spacing: 12) {
            Button(action: onDecline) {
                Text(decline).frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered)
            Button {
                onApprove?()
            } label: {
                Text(approve).frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .disabled(onApprove == nil)
        }
        .controlSize(.large)
    }
}

#Preview("Verify code") {
    ShareVerification(title: L10n.phoneShareConfirmTitle, digits: "025816", seconds: 92, confirm: {}, cancel: {})
}

#Preview("Delivery unconfirmed") {
    BrowserShareResult(title: L10n.webShareUncertainTitle, detail: L10n.webShareUncertainText, outcome: .uncertain)
}
#endif
