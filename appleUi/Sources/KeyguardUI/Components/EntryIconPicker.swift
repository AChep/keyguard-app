import KeyguardShared
import SwiftUI

struct EntryIconPicker: View {
    let picker: AddIconPickerSnapshot
    let select: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @FocusState private var focusedID: String?

    var body: some View {
        ModalSheet(title: picker.title, detents: [.medium, .large], dismissLabel: L10n.cancel) {
            VStack(spacing: 12) {
                option(picker.automatic, automatic: true)
                grid
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
        } actions: {
            Button(picker.chooseImage.title, systemImage: picker.chooseImage.systemImage) {
                select(picker.chooseImage.id)
                dismiss()
            }
        }
    }

    private var grid: some View {
        ScrollViewReader { scroll in
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 6)], spacing: 6) {
                    ForEach(picker.groups, id: \.id) { group in
                        Section(group.title) {
                            ForEach(group.icons, id: \.id) { icon in
                                option(icon)
                                    .id(icon.id)
                            }
                        }
                    }
                }
                .padding(.vertical, 8)
                .padding(.horizontal, 4)
            }
            .onAppear {
                if picker.selected.id != picker.automatic.id {
                    scroll.scrollTo(picker.selected.id, anchor: .center)
                }
                focusedID = picker.selected.id
            }
        }
    }

    private func option(_ icon: AddIconOptionSnapshot, automatic: Bool = false) -> some View {
        let selected = icon.id == picker.selected.id
        let fill = selected ? Color.accentColor.opacity(0.18) : (automatic ? Color.secondary.opacity(0.1) : .clear)
        return Button {
            dismiss()
            select(icon.id)
        } label: {
            HStack {
                if let png = icon.png {
                    FaviconView(iconKey: "png:" + png, placeholder: nil, fallbackSymbol: icon.systemImage, size: 32)
                } else {
                    Image(systemName: icon.systemImage)
                        .font(.title3)
                }
                if automatic { Text(icon.title) }
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(fill, in: .rect(cornerRadius: 14))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .focused($focusedID, equals: icon.id)
        .accessibilityLabel(Text(icon.title))
        .accessibilityAddTraits(selected ? .isSelected : [])
        .help(icon.title)
    }
}
