import SwiftUI
import KeyguardShared

private struct AddTypeOption: Identifiable {
    let id: String
    let title: String
    let systemImage: String
}

struct AddTypeChooser: View {
    let mode: AddSheetMode
    let canCreateFileSend: Bool
    let select: (String) -> Void

    private var typeOptions: [AddTypeOption] {
        switch mode {
        case .cipher:
            return [
                AddTypeOption(id: "Login", title: L10n.cipherTypeLogin, systemImage: "person.crop.circle"),
                AddTypeOption(id: "SecureNote", title: L10n.additemTypeSecureNoteTitle, systemImage: "note.text"),
                AddTypeOption(id: "Card", title: L10n.cipherTypeCard, systemImage: "creditcard"),
                AddTypeOption(id: "Identity", title: L10n.cipherTypeIdentity, systemImage: "person.text.rectangle"),
                AddTypeOption(id: "SshKey", title: L10n.cipherTypeSshKey, systemImage: "key"),
                AddTypeOption(id: "GpgKey", title: L10n.cipherTypeGpgKey, systemImage: "key.horizontal"),
            ]
        case .send:
            var options = [
                AddTypeOption(id: "Text", title: L10n.sendTypeText, systemImage: "text.alignleft")
            ]
            if canCreateFileSend {
                options.append(AddTypeOption(id: "File", title: L10n.sendTypeFile, systemImage: "doc"))
            }
            return options
        }
    }

    var body: some View {
        Form {
            Section {
                ForEach(typeOptions) { option in
                    Button {
                        select(option.id)
                    } label: {
                        HStack {
                            Label {
                                Text(option.title)
                            } icon: {
                                Image(systemName: option.systemImage)
                                    .foregroundStyle(.tint)
                                    .frame(width: 20)
                            }
                            Spacer()
                            #if os(iOS)
                            Image(systemName: "chevron.forward")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(.tertiary)
                            #endif
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .formStyle(.grouped)
    }
}
