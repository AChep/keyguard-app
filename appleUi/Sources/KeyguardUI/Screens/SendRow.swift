import SwiftUI
import KeyguardShared

struct SendRow: View {
    let item: SendListItemSnapshot

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: sendTypeSymbol(item.typeIcon))
                .foregroundStyle(.tint)
                .frame(width: 24)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.title)
                    .font(.body)
                if let text = item.text, !text.isEmpty {
                    Text(text)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }
}

/// The SF Symbol of a Send of the type named [type], a `DSend.Type` name.
func sendTypeSymbol(_ type: String?) -> String {
    switch type {
    case "Text": return "text.alignleft"
    case "File": return "doc"
    case "Item": return "list.bullet"
    default: return "paperplane"
    }
}
