import SwiftUI

/// One option of a single choice in a wizard step.
struct WizardChoiceRow: View {
    let title: String
    var detail: String? = nil
    let systemImage: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: systemImage)
                    .font(.title3.weight(.medium))
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                    .foregroundStyle(.tint)
                    .frame(width: 36)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.headline).foregroundStyle(.primary)
                    if let detail {
                        Text(detail).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                    .foregroundStyle(selected ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                    .accessibilityHidden(true)
            }
            .padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct WizardErrorLabel: View {
    let message: String

    var body: some View {
        Label(message, systemImage: "exclamationmark.circle")
            .foregroundStyle(Color(platform: .platformDanger))
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// The system's disabled prominent button loses its outline and label against a material bar.
/// Use a legible inactive label while preserving the native enabled action and disabled semantics.
struct WizardPrimaryStyle: PrimitiveButtonStyle {
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        #if os(iOS)
        if enabled {
            Button(configuration).buttonStyle(.borderedProminent)
        } else {
            configuration.label
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
                .frame(minHeight: 50)
                .foregroundStyle(Color.primary.opacity(0.62))
                .background(Color.primary.opacity(0.08), in: Capsule())
        }
        #else
        Button(configuration).buttonStyle(.borderedProminent)
        #endif
    }
}

/// Only ordinary navigation and form submission are eligible for a default keyboard shortcut.
struct WizardPrimaryButton<Label: View>: View {
    var defaultAction = true
    let action: () -> Void
    @ViewBuilder let label: () -> Label

    var body: some View {
        Button(action: action) {
            label()
                .fontWeight(.semibold)
                .fixedSize(horizontal: false, vertical: true)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 4)
        }
        .buttonStyle(WizardPrimaryStyle())
        .controlSize(.large)
        .keyboardShortcut(defaultAction ? .defaultAction : nil)
    }
}

enum WizardFooterLayout {
    static let padding: CGFloat = 16
    #if os(macOS)
    static let maximumWidth: CGFloat = 500
    #else
    static let maximumWidth: CGFloat = 448
    #endif
}

extension View {
    /// Reserve space for the first control and for the last line of a section footer.
    func wizardFormStyle() -> some View {
        self.formStyle(.grouped)
            #if os(iOS)
        .listSectionSpacing(16)
        .contentMargins(.vertical, 16, for: .scrollContent)
            #endif
    }

    /// Keep the action aligned with the form, with an opaque backdrop behind scrolling values.
    func wizardFooter<Footer: View>(isVisible: Bool = true, @ViewBuilder _ footer: () -> Footer) -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) {
            if isVisible {
                footer()
                    .frame(maxWidth: WizardFooterLayout.maximumWidth)
                    .frame(maxWidth: .infinity)
                    .padding(WizardFooterLayout.padding)
                    #if os(iOS)
                .background(Color(uiColor: .secondarySystemBackground))
                .overlay(alignment: .top) { Divider() }
                    #else
                .background(.bar)
                    #endif
            }
        }
    }
}
