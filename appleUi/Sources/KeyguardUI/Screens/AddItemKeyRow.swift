import SwiftUI
import KeyguardShared

struct AddItemKeyRow: View {
    @Environment(AddFormModel.self) private var addItemModel
    let item: AddItemSnapshot

    var body: some View {
        if item.kind == .sshKey {
            sshKeyRow
        } else {
            gpgKeyRow
        }
    }

    // MARK: - SSH key

    @ViewBuilder
    private var sshKeyRow: some View {
        if let key = item.sshKey, key.hasKey {
            VStack(alignment: .leading, spacing: 8) {
                if !key.fingerprint.isEmpty {
                    labeled(L10n.fingerprint, key.fingerprint)
                }
                if !key.publicKey.isEmpty {
                    labeled(L10n.publicKey, key.publicKey)
                }
            }
        }
        keyActions(hasKey: item.sshKey?.hasKey == true, isGpg: false)
            .disabled(item.sshKey?.canChange != true)
    }

    // MARK: - GPG key

    @ViewBuilder
    private var gpgKeyRow: some View {
        if let key = item.gpgKey, key.hasKey {
            VStack(alignment: .leading, spacing: 8) {
                if !key.fingerprint.isEmpty {
                    labeled(L10n.fingerprint, key.fingerprint)
                }
                if !key.publicKey.isEmpty {
                    labeled(L10n.publicKey, key.publicKey)
                }
            }
        }
        keyActions(hasKey: item.gpgKey?.hasKey == true, isGpg: true)
            .disabled(item.gpgKey?.canChange != true)
        if let action = item.gpgKey?.userIdsAction {
            Button {
                addItemModel.invokeAddAction(id: action.id)
            } label: {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(action.title)
                            .foregroundStyle(.primary)
                        if let summary = item.gpgKey?.userIdsSummary {
                            Text(summary)
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    Image(systemName: "chevron.forward")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(.tertiary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(!action.enabled)
        }
    }

    @ViewBuilder
    private func keyActions(hasKey: Bool, isGpg: Bool) -> some View {
        if hasKey {
            Menu(L10n.additemKeyReplaceTitle) {
                keyActionButtons(isGpg: isGpg)
            }
            .menuStyle(.borderlessButton)
        } else {
            keyActionButtons(isGpg: isGpg)
        }
    }

    @ViewBuilder
    private func keyActionButtons(isGpg: Bool) -> some View {
        Button(
            L10n.additemKeyGenerateTitle(isGpg ? L10n.protocolGpg : L10n.protocolSsh), systemImage: "arrow.clockwise"
        ) {
            addItemModel.startKeyGenerator(item: item)
        }
        .labelStyle(.titleAndIcon)
        if let importAction = item.actions.first {
            Button(
                isGpg ? L10n.keyImportTitle(L10n.protocolGpg) : L10n.additemKeyImportTitle,
                systemImage: "square.and.arrow.down"
            ) {
                addItemModel.invokeAddAction(id: importAction.id)
            }
            .labelStyle(.titleAndIcon)
        }
    }

    private func labeled(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label)
                .font(.caption)
                .foregroundStyle(.secondary)
            Text(value)
                .font(.body.monospaced())
                .textSelection(.enabled)
                .lineLimit(2)
                .truncationMode(.middle)
                // Refresh the selectable native text's accessibility value when
                // an imported key replaces the preview.
                .id(value)
        }
    }
}
