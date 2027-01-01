import SwiftUI

extension EnvironmentValues {
    var compactWizardLayout: Bool {
        #if os(iOS)
        dynamicTypeSize.isAccessibilitySize || verticalSizeClass == .compact
        #else
        dynamicTypeSize.isAccessibilitySize
        #endif
    }
}

extension ShapeStyle where Self == Color {
    /// Supporting text of a step, with more contrast than the secondary style.
    static var wizardDetail: Color { Color.primary.opacity(0.72) }
}

/// The title of a step, announced when it changes.
struct WizardHeading: View {
    @Environment(\.compactWizardLayout) private var compact
    let title: String

    var body: some View {
        Text(title)
            .font(compact ? .headline : .title2.weight(.semibold))
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
            .onChange(of: title, initial: true) { _, text in
                AccessibilityNotification.Announcement(text).post()
            }
    }
}

/// Compact step identity and progress for a multi-step flow.
struct WizardHeader: View {
    @Environment(\.compactWizardLayout) private var compact
    let title: String
    let subtitle: String
    let systemImage: String
    let step: Int
    let stepCount: Int

    var body: some View {
        VStack(alignment: .leading, spacing: compact ? 12 : 16) {
            WizardProgress(step: step, stepCount: stepCount) { EmptyView() }
            WizardStepTitle(title: title, subtitle: subtitle, systemImage: systemImage)
        }
    }
}

/// A step heading in a grouped form, separate from the settings below it.
struct WizardHeaderSection: View {
    @ViewBuilder let header: WizardHeader

    var body: some View {
        Section {
            header
                .padding(.vertical, 8)
                .listRowBackground(Color.clear)
        }
    }
}

/// Separated from the title so searchable lists can keep progress above their scrolling content.
struct WizardProgress<Trailing: View>: View {
    let step: Int
    let stepCount: Int
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ViewThatFits(in: .horizontal) {
                HStack {
                    label.fixedSize()
                    Spacer()
                    trailing().fixedSize()
                }
                VStack(alignment: .leading, spacing: 8) {
                    label
                    trailing()
                }
            }
            HStack(spacing: 6) {
                ForEach(0..<max(stepCount, 0), id: \.self) { index in
                    Capsule()
                        .fill(.quaternary)
                        .overlay {
                            if index < step {
                                Capsule()
                                    .fill(Color.accentColor)
                            }
                        }
                }
            }
            .frame(height: 4)
            .accessibilityHidden(true)
        }
    }

    private var label: some View {
        Text(L10n.prefItemAutomaticBackupsWizardStepLabel(step, stepCount))
            .font(.subheadline.weight(.medium))
            .foregroundStyle(.wizardDetail)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct WizardStepTitle: View {
    @Environment(\.compactWizardLayout) private var compact
    @ScaledMetric(relativeTo: .title2) private var tileSize = 36.0

    let title: String
    let subtitle: String
    let systemImage: String

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                if !compact {
                    Image(systemName: systemImage)
                        .font(.title3.weight(.medium))
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                        .foregroundStyle(Color.accentColor)
                        .frame(width: min(tileSize, 44), height: min(tileSize, 44))
                        .background(Color.accentColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                        .accessibilityHidden(true)
                }
                WizardHeading(title: title)
            }
            if !subtitle.isEmpty {
                Text(subtitle)
                    .font(.subheadline)
                    .foregroundStyle(.wizardDetail)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

#Preview {
    ScrollView {
        WizardHeader(
            title: "Protect your vault",
            subtitle: "Choose where to keep your encrypted backups.",
            systemImage: "externaldrive.badge.checkmark",
            step: 1,
            stepCount: 4
        )
        .padding()
    }
}
