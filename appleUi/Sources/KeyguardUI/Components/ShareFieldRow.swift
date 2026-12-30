import SwiftUI

/// One list row per field. Read the complete name across the bridge only when displaying it.
struct ShareFieldRow<Content: View>: View {
    let index: Int?
    let preview: String?
    let name: () -> String
    @ViewBuilder var content: (String) -> Content
    @State private var expanded = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            content(preview ?? name())
            if preview != nil, let index {
                DisclosureGroup(L10n.vaultShareFullFieldName(index + 1), isExpanded: $expanded) {
                    if expanded { ReceivedValue(value: name()) }
                }
                .font(.subheadline)
            }
        }
    }
}
