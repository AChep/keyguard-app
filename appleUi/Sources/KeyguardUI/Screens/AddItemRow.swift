import SwiftUI
import KeyguardShared

struct AddItemRow: View {
    @Environment(AddFormModel.self) var addItemModel
    let item: AddItemSnapshot
    var focusRequest: Binding<String?> = .constant(nil)

    #if os(iOS)
    @State private var scanningTotp = false
    #endif

    var body: some View {
        let kind = item.kind
        if kind == AddItemKind.title {
            simpleField(label: L10n.genericName)
        } else if kind == AddItemKind.username {
            simpleField(label: L10n.username, hint: .username)
        } else if kind == AddItemKind.password {
            simpleField(label: item.title ?? L10n.password, hint: .password)
        } else if kind == AddItemKind.link {
            linkRow
        } else if kind == AddItemKind.text {
            simpleField(label: item.title)
        } else if kind == AddItemKind.note {
            simpleField(label: L10n.notes)
        } else if kind == AddItemKind.totp {
            totpRow
        } else if kind == AddItemKind.url {
            urlRow
        } else if kind == AddItemKind.fieldText {
            customFieldRow
        } else if kind == AddItemKind.fieldSwitch {
            customSwitchRow
        } else if kind == AddItemKind.fieldLinkedId {
            linkedIdRow
        } else if kind == AddItemKind.tags {
            tagsRow
        } else if kind == AddItemKind.passkey {
            passkeyRow
        } else if kind == AddItemKind.attachment {
            attachmentRow
        } else if kind == AddItemKind.sshKey || kind == AddItemKind.gpgKey {
            AddItemKeyRow(item: item)
        } else if kind == AddItemKind.enumField {
            enumRow
        } else if kind == AddItemKind.switchField {
            switchRow
        } else if kind == AddItemKind.dateMonthYear {
            dateMonthYearRow
        } else if kind == AddItemKind.dateTime {
            dateTimeRow
        } else if kind == AddItemKind.add {
            addMenuRow
        } else if kind == AddItemKind.suggestion {
            suggestionRow
        }
    }

    // MARK: - Generic field

    private var firstField: AddTextFieldSnapshot? { item.fields.first }

    private func simpleField(label: String?, hint: AddFieldInputHint = .plain) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(item.fields, id: \.id) { field in
                fieldEditor(field: field, fallbackLabel: label, hint: hint)
            }
        }
    }

    func fieldEditor(
        field: AddTextFieldSnapshot,
        fallbackLabel: String?,
        hint: AddFieldInputHint = .plain
    ) -> some View {
        AddFieldEditor(
            field: field,
            focusRequest: focusRequest,
            fallbackLabel: fallbackLabel,
            hint: hint == .plain ? AddFieldInputHint(purpose: field.purpose) : hint,
            onChange: { addItemModel.editAddField(id: field.id, revision: field.field.textRevision, text: $0) },
            onAutofill: { addItemModel.setAddFieldText(id: field.id, text: $0) }
        )
    }

    private var linkRow: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text(item.title ?? L10n.cipherLinkUnavailableTitle)
                if let text = item.text, !text.isEmpty {
                    Text(text).font(.subheadline).foregroundStyle(.secondary)
                }
            }
            Spacer()
            overflowMenu(item.options)
        }
    }

    // MARK: - TOTP (manual secret + iOS camera QR scan)

    private var totpRow: some View {
        #if os(iOS)
        return HStack(spacing: 8) {
            simpleField(label: L10n.additemLoginTotpLabel, hint: .totp)
            if let scanId = item.totpScanId {
                Button {
                    scanningTotp = true
                } label: {
                    Label(L10n.scanqrTitle, systemImage: "qrcode.viewfinder")
                        .touchTarget()
                }
                .labelStyle(.iconOnly)
                .buttonStyle(.borderless)
                .sheet(isPresented: $scanningTotp) {
                    QRScannerView { value in
                        addItemModel.scanAddTotp(id: scanId, value: value)
                    }
                }
            }
        }
        #else
        return simpleField(label: L10n.additemLoginTotpLabel, hint: .totp)
        #endif
    }

    // MARK: - URL (text + match-type dropdown + overflow)

    private var urlRow: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let field = firstField {
                fieldEditor(field: field, fallbackLabel: L10n.additemLoginUriLabel, hint: .url)
            }
            HStack {
                if !item.options.isEmpty {
                    dropdown(
                        title: item.enumValue ?? L10n.uriMatchDetectionTitle,
                        options: item.options
                    )
                }
                Spacer()
                overflowMenu(item.actions)
            }
        }
    }

    // MARK: - Custom fields

    private var customFieldRow: some View {
        HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(item.fields, id: \.id) { field in
                    fieldEditor(field: field, fallbackLabel: nil)
                }
            }
            overflowMenu(item.actions)
        }
    }

    @ViewBuilder
    private var tagsRow: some View {
        if let tags = item.tags {
            TagTokenField(snapshot: tags) { id, text in
                addItemModel.setAddField(id: id, text: text)
            }
        }
    }

    private var customSwitchRow: some View {
        HStack(spacing: 8) {
            if let field = firstField {
                fieldEditor(field: field, fallbackLabel: L10n.genericName)
            }
            switchToggle(
                label: firstField?.value.isEmpty == false ? firstField?.value : L10n.customFieldToggleBooleanValue
            )
            .labelsHidden()
            overflowMenu(item.actions)
        }
    }

    private var linkedIdRow: some View {
        HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .leading, spacing: 8) {
                if let field = firstField {
                    fieldEditor(field: field, fallbackLabel: L10n.genericName)
                }
                if let value = item.enumValue, !item.options.isEmpty {
                    dropdown(title: value, options: item.options)
                }
            }
            overflowMenu(item.actions)
        }
    }

    // MARK: - Passkey

    private var passkeyRow: some View {
        HStack(spacing: 8) {
            Image(systemName: "person.badge.key")
                .foregroundStyle(.tint)
            VStack(alignment: .leading, spacing: 2) {
                Text(L10n.passkey)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Text(item.passkeyName ?? "—")
            }
            Spacer()
            overflowMenu(item.actions)
        }
    }

    // MARK: - Attachment

    private var attachmentRow: some View {
        HStack(spacing: 8) {
            Image(systemName: "paperclip")
                .foregroundStyle(.secondary)
                .overlay(alignment: .bottomTrailing) {
                    if let attachment = item.attachment {
                        attachmentSyncBadge(synced: attachment.synced)
                    }
                }
            if let field = firstField {
                fieldEditor(field: field, fallbackLabel: L10n.fileNamePlaceholder)
            }
            if let size = item.attachment?.size {
                Text(size)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            overflowMenu(item.actions)
        }
        .fileDropTarget(text: item.attachment?.dropText) { url in
            addItemModel.dropFile(onItem: item.id, url: url)
        }
    }

    private func attachmentSyncBadge(synced: Bool) -> some View {
        Image(systemName: synced ? "checkmark.icloud.fill" : "icloud.and.arrow.up.fill")
            .font(.system(size: 8, weight: .semibold))
            .foregroundStyle(.tint)
            .padding(1)
            .background(.background, in: Circle())
            .offset(x: 5, y: 4)
            .accessibilityLabel(L10n.fileStatusPendingUpload)
            .accessibilityHidden(synced)
    }
}
