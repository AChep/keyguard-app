import SwiftUI
import KeyguardShared

extension AddItemRow {
    // MARK: - Enum dropdown

    var enumRow: some View {
        LabeledContent(item.title ?? "") {
            // Some shared producers publish only a display value, without a
            // selected option (custom Send dates, for example).
            dropdown(title: item.enumValue ?? "", options: item.options)
        }
    }

    // MARK: - Switch

    var switchRow: some View {
        switchToggle(label: item.title)
    }

    func switchToggle(label: String?) -> some View {
        let binding = Binding<Bool>(
            get: { item.switchValue },
            set: { value in
                if let id = item.switchId { addItemModel.setAddSwitch(id: id, value: value) }
            }
        )
        return Toggle(isOn: binding) {
            VStack(alignment: .leading, spacing: 2) {
                if let label = label, !label.isEmpty {
                    Text(label)
                }
                if let text = item.text, !text.isEmpty {
                    Text(text)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .disabled(!item.switchEnabled)
    }

    // MARK: - Dates

    var dateMonthYearRow: some View {
        LabeledContent(item.title ?? "") {
            HStack(spacing: 8) {
                ForEach(item.fields, id: \.id) { field in
                    fieldEditor(field: field, fallbackLabel: nil)
                }
                if let pick = item.actions.first {
                    Button {
                        addItemModel.invokeAddAction(id: pick.id)
                    } label: {
                        Label(L10n.datepickerTitle, systemImage: "calendar")
                            .touchTarget()
                    }
                    .labelStyle(.iconOnly)
                    .buttonStyle(.borderless)
                }
            }
        }
    }

    var dateTimeRow: some View {
        HStack(spacing: 8) {
            ForEach(item.actions, id: \.id) { action in
                Button(action.title.isEmpty ? L10n.select : action.title) {
                    addItemModel.invokeAddAction(id: action.id)
                }
                .buttonStyle(.borderless)
            }
        }
    }

    // MARK: - Add-more menu

    private var addMenuTitle: String {
        guard let title = item.title, !title.isEmpty else { return L10n.add }
        return title
    }

    var addMenuRow: some View {
        Menu {
            ForEach(item.options, id: \.id) { option in
                Button(option.title) { addItemModel.invokeAddAction(id: option.id) }
            }
        } label: {
            Label(addMenuTitle, systemImage: "plus")
                .labelStyle(.titleAndIcon)
        }
        .menuStyle(.borderlessButton)
    }

    // MARK: - Suggestions

    var suggestionRow: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(item.options, id: \.id) { option in
                Button {
                    addItemModel.invokeAddAction(id: option.id)
                } label: {
                    HStack {
                        Text(option.title)
                        Spacer()
                        if option.selected {
                            Image(systemName: "checkmark")
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(option.selected ? .isSelected : [])
            }
        }
    }

    // MARK: - Shared bits

    func dropdown(title: String, options: [AddActionSnapshot]) -> some View {
        Menu {
            ForEach(options, id: \.id) { option in
                Button {
                    addItemModel.invokeAddAction(id: option.id)
                } label: {
                    if option.selected {
                        Label(option.title, systemImage: "checkmark")
                    } else {
                        Text(option.title)
                    }
                }
            }
        } label: {
            Text(title)
        }
        .menuStyle(.borderlessButton)
        .fixedSize()
    }

    @ViewBuilder
    func overflowMenu(_ actions: [AddActionSnapshot]) -> some View {
        if !actions.isEmpty {
            Menu {
                ForEach(actions, id: \.id) { action in
                    Button(role: action.danger ? .destructive : nil) {
                        addItemModel.invokeAddAction(id: action.id)
                    } label: {
                        if action.selected {
                            Label(action.title, systemImage: "checkmark")
                        } else {
                            Text(action.title)
                        }
                    }
                }
            } label: {
                Label(L10n.moreActions, systemImage: "ellipsis.circle")
                    .touchTarget()
            }
            .labelStyle(.iconOnly)
            .menuStyle(.borderlessButton)
            .fixedSize()
        }
    }
}
