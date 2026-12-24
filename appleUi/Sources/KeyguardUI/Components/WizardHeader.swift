import SwiftUI

/// Compact step identity and progress for a multi-step flow.
struct WizardHeader: View {
    let title: String
    let subtitle: String
    let systemImage: String
    let step: Int
    let stepCount: Int

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            WizardProgress(step: step, stepCount: stepCount) { EmptyView() }
            WizardStepTitle(title: title, subtitle: subtitle, systemImage: systemImage)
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
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)
    }
}

struct WizardStepTitle: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let title: String
    let subtitle: String
    let systemImage: String

    @ScaledMetric(relativeTo: .title2) private var iconSize = 48

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            titleLayout {
                Image(systemName: systemImage)
                    .font(.title2)
                    .foregroundStyle(Color.accentColor)
                    .frame(width: iconSize, height: iconSize)
                    .background {
                        RoundedRectangle(cornerRadius: 14)
                            .fill(Color.accentColor.opacity(0.12))
                    }
                    .accessibilityHidden(true)

                Text(title)
                    .font(.title2.bold())
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
            }

            if !subtitle.isEmpty {
                Text(subtitle)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var titleLayout: AnyLayout {
        dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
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
