import SwiftUI

/// Keep review values in a second column and read each pair as a single accessibility element.
struct WizardSummaryRow: View {
    @Environment(\.dynamicTypeSize) private var type
    let title: String
    let value: String
    let systemImage: String
    var warning = false

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Image(systemName: systemImage)
                .font(.body.weight(.medium))
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .foregroundStyle(warning ? Color.orange : Color.secondary)
                .frame(width: 24)
                .accessibilityHidden(true)
            if type.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 4) {
                    label
                    content
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                HStack(alignment: .firstTextBaseline, spacing: 16) {
                    label.frame(maxWidth: .infinity, alignment: .leading)
                    content.frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .padding(.vertical, 4)
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityValue(value)
    }

    private var label: some View {
        Text(title).font(.subheadline).foregroundStyle(.wizardDetail)
    }

    private var content: some View {
        Text(value).font(.body.weight(warning ? .semibold : .medium)).foregroundStyle(.primary)
    }
}
