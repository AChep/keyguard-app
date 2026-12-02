import SwiftUI
import KeyguardShared

/// A context menu, or an accessibility action, copies the row's full value.
struct AttachmentPreviewJsonRow: View {
    let row: AttachmentPreviewJsonNodeSnapshot
    let expanded: Bool
    let toggle: () -> Void
    let copy: () -> Void

    private var text: AttachmentPreviewJsonRowText { AttachmentPreviewJsonRowText(row: row) }

    var body: some View {
        let title = text.copyTitle
        content
            .contextMenu {
                Button(title, systemImage: "doc.on.doc", action: copy)
            }
            .accessibilityAction(named: title, copy)
    }

    @ViewBuilder
    private var content: some View {
        if row.expandable {
            Button(action: toggle) {
                label
                    .touchTarget()
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(text.accessibilityLabel)
            .accessibilityValue(text.accessibilityValue(expanded: expanded))
        } else {
            label
                .touchTarget()
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(text.accessibilityLabel)
        }
    }

    private var label: some View {
        VStack(alignment: .leading, spacing: 4) {
            DetailAccessoryRow {
                DetailRowLabel(
                    title: row.key,
                    subtitle: text.value,
                    disclosure: row.expandable ? (expanded ? "chevron.down" : "chevron.forward") : nil
                )
                .lineLimit(2)
            } accessories: {
                Text(text.typeName)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            if row.depth > 3 {
                Text(row.parentPath)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
        }
    }
}

/// The strings a JSON row shows and announces.
struct AttachmentPreviewJsonRowText {
    let row: AttachmentPreviewJsonNodeSnapshot

    /// Objects and arrays copy as JSON, other values as plain text.
    var copyTitle: String {
        row.type == .object || row.type == .array ? L10n.copyJson : L10n.copyValue
    }

    var typeName: String {
        switch row.type {
        case .object: L10n.attachmentPreviewJsonObject
        case .array: L10n.attachmentPreviewJsonArray
        case .string: L10n.attachmentPreviewJsonString
        case .number: L10n.attachmentPreviewJsonNumber
        case .boolean: L10n.attachmentPreviewJsonBoolean
        default: L10n.attachmentPreviewJsonNull
        }
    }

    var value: String {
        if row.type == .object {
            return L10n.attachmentPreviewJsonProperties(Int(row.childCount))
        }
        if row.type == .array {
            return L10n.attachmentPreviewJsonItems(Int(row.childCount))
        }
        return row.value ?? ""
    }

    var accessibilityLabel: String {
        let context = row.depth > 3 ? [row.parentPath] : []
        return ([row.key, typeName, value] + context).joined(separator: ", ")
    }

    func accessibilityValue(expanded: Bool) -> String {
        expanded ? L10n.attachmentPreviewJsonExpanded : L10n.attachmentPreviewJsonCollapsed
    }
}
