import SwiftUI
import KeyguardShared

/// Uses a single primary button when the producer already gave it the row's title.
struct DetailActionRow: View {
    let item: VaultItemSnapshot
    let invoke: (String) -> Void

    private var badgeCount: Int? { item.badgeCount?.intValue }

    private var primaryAction: VaultActionSnapshot? {
        guard item.actions.count == 1, let action = item.actions.first else { return nil }
        return action.title == item.title || (item.title == nil && action.title == item.text) ? action : nil
    }

    var body: some View {
        if let clickActionId = item.clickActionId {
            DetailAccessoryRow {
                Button {
                    invoke(clickActionId)
                } label: {
                    DetailRowLabel(
                        title: item.title ?? "",
                        subtitle: item.text,
                        disclosure: "chevron.forward",
                        badgeCount: badgeCount
                    )
                    .touchTarget()
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            } accessories: {
                DetailActionMenu(actions: item.actions.filter { $0.id != clickActionId }, invoke: invoke)
            }
        } else if let action = primaryAction {
            Button(role: action.danger ? .destructive : nil) {
                invoke(action.id)
            } label: {
                DetailRowLabel(
                    title: action.title,
                    subtitle: item.text == action.title ? nil : item.text,
                    badgeCount: badgeCount
                )
                .foregroundStyle(.tint)
                .touchTarget()
                .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .tint(action.danger ? Color(platform: .platformDanger) : nil)
        } else {
            VStack(alignment: .leading, spacing: 8) {
                if let title = item.title, !title.isEmpty {
                    DetailRowLabel(title: title, subtitle: item.text, badgeCount: badgeCount)
                } else if let text = item.text, !text.isEmpty {
                    Text(text)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .textSelection(.enabled)
                }
                if !item.actions.isEmpty {
                    FlowLayout(spacing: 8, clampsToWidth: true) {
                        BorderedActionButtons(actions: item.actions, invoke: invoke)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
