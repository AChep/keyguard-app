import SwiftUI
import KeyguardShared
#if os(iOS)
import UniformTypeIdentifiers
#endif

enum AddSheetMode {
    case cipher
    case send
}

/// A generated-value prefill from the generator's "create login / SSH key" action.
struct AddCipherPrefill: Identifiable {
    let id = UUID()
    let type: String
    let name: String?
    let username: String?
    let password: String?
}

struct AddEditPrefill: Identifiable {
    let id = UUID()
    let requestId: String
    let isSend: Bool
}

struct AddItemSheetContent: View {
    @Environment(AddFormModel.self) private var addItemModel
    private var dialogsModel: DialogsModel? { addItemModel.dialogs }
    @Environment(\.dismiss) private var dismiss

    let mode: AddSheetMode
    /// Skips the type chooser and starts the form prefilled.
    let prefill: AddCipherPrefill?
    /// Edit or clone request: skips the type chooser and starts the form from the stashed model.
    let editRequest: AddEditPrefill?
    let receiver: ItemReceiveSession?
    /// Whether an account can create a File send; the Send type chooser hides
    /// File otherwise, as the shared list does.
    let canCreateFileSend: Bool

    @State private var chosenType: String?
    @State private var didStartObservation = false
    @State private var showingIconPicker = false
    @State private var pendingImagePicker: String?
    @State private var selectedError: String?
    @State private var focusRequest: String?

    init(
        mode: AddSheetMode,
        prefill: AddCipherPrefill? = nil,
        editRequest: AddEditPrefill? = nil,
        receiver: ItemReceiveSession? = nil,
        canCreateFileSend: Bool = true
    ) {
        self.mode = mode
        self.prefill = prefill
        self.editRequest = editRequest
        self.receiver = receiver
        self.canCreateFileSend = canCreateFileSend
        // The edit form has no type chooser. The concrete cipher / Send type
        // comes from the stashed model, so any non-nil placeholder skips the chooser.
        _chosenType = State(initialValue: prefill?.type ?? (editRequest != nil || receiver != nil ? "" : nil))
    }

    private var isEditing: Bool { editRequest != nil }

    private var form: AddItemFormSnapshot { addItemModel.addForm }

    private var userIds: AddGpgUserIdsSnapshot? {
        form.items.compactMap { $0.gpgKey?.userIds }.first
    }

    /// The list is an in-place step like the key generator, so it steps back
    /// rather than reading as closing the whole editor.
    private var userIdsDismissLabel: String? {
        guard let userIds else { return nil }
        return userIds.page == .list ? L10n.additemKeyGeneratorBackTitle : userIds.back.title
    }

    // Present the document picker only after the icon sheet has closed.
    private func openPendingImagePicker() {
        guard let id = pendingImagePicker else { return }
        pendingImagePicker = nil
        addItemModel.invokeAddAction(id: id)
    }

    private func requestExit() {
        if let userIds {
            if userIds.back.enabled { addItemModel.invokeAddAction(id: userIds.back.id) }
        } else if addItemModel.keyGenerator != nil {
            addItemModel.stopKeyGenerator()
        } else if form.editor != nil {
            addItemModel.requestEditorExit()
        } else {
            dismiss()
        }
    }

    var body: some View {
        ModalSheet(
            title: userIds?.title ?? addItemModel.keyGenerator?.title ?? sheetTitle,
            width: 520,
            height: 600,
            detents: [.large],
            dismissLabel: userIdsDismissLabel
                ?? (addItemModel.keyGenerator == nil ? L10n.cancel : L10n.additemKeyGeneratorBackTitle),
            dismissEnabled: userIds?.back.enabled ?? (form.editor?.saving != true),
            onDismiss: requestExit
        ) {
            Group {
                if let userIds {
                    AddGpgUserIdsView(snapshot: userIds, model: addItemModel)
                } else if let generator = addItemModel.keyGenerator {
                    AddKeyGeneratorView(model: generator)
                } else if chosenType == nil {
                    AddTypeChooser(
                        mode: mode,
                        canCreateFileSend: canCreateFileSend,
                        select: select(type:)
                    )
                } else {
                    formView
                }
            }
        } actions: {
            if let userIds {
                if let action = userIds.confirm {
                    // A destructive action is never the default button.
                    Button(action.title, role: action.destructive ? .destructive : nil) {
                        addItemModel.invokeAddAction(id: action.id)
                    }
                    .keyboardShortcut(action.destructive ? nil : .defaultAction)
                    .disabled(!action.enabled)
                }
            } else if let generator = addItemModel.keyGenerator {
                Button(L10n.additemKeyUseTitle) { addItemModel.useGeneratedKey() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(!generator.snapshot.canUseKey)
            } else if chosenType != nil {
                EditorSaveButton(
                    isDefault: true,
                    saving: form.editor?.saving == true,
                    title: form.editor?.primaryActionTitle ?? L10n.save,
                    action: addItemModel.submitAddItem
                )
                .disabled(!form.canSave)
            }
        } headerActions: {
            if chosenType != nil, userIds == nil, addItemModel.keyGenerator == nil, let picker = form.iconPicker {
                Menu {
                    Button(picker.title, systemImage: picker.selected.systemImage) {
                        showingIconPicker = true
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
        .disabled(form.editor?.saving == true || form.editor?.discardingDraft == true)
        .editorSheetExit(
            active: form.editor != nil,
            dirty: userIds != nil || form.editor?.dirty == true || form.editor?.saving == true,
            onAttempt: requestExit
        )
        .editorDiscardConfirmation(
            id: form.editor?.exitId,
            reset: form.editor?.confirmingReset == true,
            answer: addItemModel.answerEditorExit
        )
        .sheet(isPresented: $showingIconPicker, onDismiss: openPendingImagePicker) {
            if let picker = form.iconPicker {
                EntryIconPicker(picker: picker) { id in
                    if id == picker.chooseImage.id {
                        pendingImagePicker = id
                    } else {
                        addItemModel.invokeAddAction(id: id)
                    }
                }
            }
        }
        .onChange(of: addItemModel.addFormDidSave) { _, saved in
            if saved { dismiss() }
        }
        .onAppear {
            // A confirmation or picker can temporarily cover the editor. Keep
            // its producer and unsaved draft alive until the sheet is dismissed.
            guard !didStartObservation else { return }
            didStartObservation = true
            if let receiver {
                if !addItemModel.startReceivedItemObservation(receiver) { dismiss() }
            } else if let editRequest {
                if editRequest.isSend {
                    addItemModel.startEditSendObservation(requestId: editRequest.requestId)
                } else {
                    addItemModel.startEditCipherObservation(requestId: editRequest.requestId)
                }
            } else if let prefill {
                // Prefilled (generator) case: the chooser is skipped, so start the
                // producer here with the generated value.
                addItemModel.startAddCipherObservation(
                    type: prefill.type,
                    name: prefill.name,
                    username: prefill.username,
                    password: prefill.password
                )
            }
        }
        // Date requests originate from this form and must be presented above it.
        .sheet(
            item: Binding(
                get: { addItemModel.pendingDatePicker },
                set: { if $0 == nil { addItemModel.cancelDatePicker() } }
            )
        ) { pending in
            DatePickerSheet(request: pending.request) { year, month, day, hour, minute in
                addItemModel.resolveDatePicker(
                    requestId: pending.request.requestId, year: year, month: month, day: day, hour: hour, minute: minute
                )
            }
        }
        .sheet(
            isPresented: Binding(
                get: { dialogsModel?.cipherLinkPicker != nil },
                set: { if !$0 { dialogsModel?.closeCipherLinkPicker() } }
            )
        ) {
            CipherLinkPickerSheet()
        }
        .sheet(isPresented: accountPickerPresented) {
            AccountPickerView()
        }
        // A root sibling sheet replaces this editor on iOS and triggers its
        // dismissal cleanup. Present removal and other form confirmations here
        // so the existing producer and its unsaved fields remain alive.
        .sheet(isPresented: confirmationPresented) {
            ConfirmationDialogView()
        }
        #if os(iOS)
        // Present above this modal form, rather than from the covered root.
        .pendingFileImporter(session: addItemModel.filePicker)
        #endif
        // Import and mutation results arrive on the shared message bus. Native
        // sheets cover the root overlay, so keep feedback inside the editor.
        .appToastOverlay()
    }

    private var confirmationPresented: Binding<Bool> {
        Binding(
            get: { dialogsModel?.confirmation != nil },
            set: { if !$0 { dialogsModel?.closeConfirmation() } }
        )
    }

    private var accountPickerPresented: Binding<Bool> {
        Binding(
            get: { dialogsModel?.accountPicker != nil },
            set: { if !$0 { dialogsModel?.closeAccountPicker() } }
        )
    }

    private var sheetTitle: String {
        if isEditing {
            // The producer sets the title to the edited item's name; while it
            // loads, show a generic "edit" header.
            if form.loaded { return form.title }
            return mode == .cipher ? L10n.additemHeaderEditTitle : L10n.addsendHeaderEditTitle
        }
        if chosenType == nil {
            return mode == .cipher ? L10n.additemHeaderNewTitle : L10n.addsendHeaderNewTitle
        }
        return form.loaded ? form.title : L10n.loading
    }

    private func select(type: String) {
        chosenType = type
        switch mode {
        case .cipher: addItemModel.startAddCipherObservation(type: type)
        case .send: addItemModel.startAddSendObservation(type: type)
        }
    }

    // MARK: - Form

    @ViewBuilder
    private var formView: some View {
        if !form.loaded {
            LoadingIndicator()
        } else {
            ScrollViewReader { proxy in
                fields
                    .sheet(
                        isPresented: editorDialogPresented,
                        onDismiss: {
                            guard let id = selectedError else { return }
                            selectedError = nil
                            guard let target = EditorValidationTarget(id: id, items: form.items) else { return }
                            proxy.scrollTo(AddRowAnchor(id: target.rowID), anchor: .center)
                            focusRequest = target.focusID
                        }
                    ) {
                        if let id = form.editor?.reviewId {
                            EditorReviewSheet(id: id)
                                .environment(addItemModel)
                        } else if let editor = form.editor, let id = editor.validationId {
                            EditorValidationSheet(errors: editor.validationErrors) { field in
                                selectedError = field
                                addItemModel.dismissValidation(id: id)
                            }
                        }
                    }
            }
        }
    }

    private var editorDialogPresented: Binding<Bool> {
        let review = form.editor?.reviewId
        let validation = form.editor?.validationId
        return Binding(
            get: { review != nil || validation != nil },
            set: { presented in
                guard !presented else { return }
                if let review {
                    addItemModel.cancelEditorReview(id: review)
                } else if let validation {
                    addItemModel.dismissValidation(id: validation)
                }
            }
        )
    }

    private var fields: some View {
        Form {
            EditorNotice()
            if let merge = form.merge {
                Section(L10n.additemHeaderMergeTitle) {
                    AddMergeSection(merge: merge)
                }
            }
            if let favorite = form.editor?.favorite {
                Section {
                    Toggle(
                        L10n.favorite,
                        isOn: Binding(
                            get: { favorite.boolValue },
                            set: { addItemModel.setAddSwitch(id: "editor.favorite", value: $0) }
                        )
                    )
                }
            }
            if let ownership = form.ownership {
                Section {
                    OwnershipRow(ownership: ownership) {
                        addItemModel.invokeAddOwnership()
                    }
                }
            }
            ForEach(AddFormSection.sections(from: form.items)) { section in
                Section {
                    ForEach(section.items, id: \.id) { item in
                        if let editor = form.editor, let token = editor.reviewToken,
                            editor.reviewRowIds.contains(item.id)
                        {
                            Button(L10n.editorReview) { addItemModel.openEditorReview(token: token) }
                        }
                        AddItemRow(item: item, focusRequest: $focusRequest)
                            .id(AddRowAnchor(id: item.id))
                        if item.kind == .enumField || item.kind == .attachment,
                            let issue = form.editor?.validationErrors.first(where: { $0.fieldId == item.id })
                        {
                            Text(issue.message).font(.footnote).foregroundStyle(.red)
                        }
                    }
                } header: {
                    if let title = section.title, !title.isEmpty {
                        Text(title)
                    }
                }
            }
            if !form.actions.isEmpty {
                Section {
                    ForEach(form.actions, id: \.id) { action in
                        AddFormAction(action: action)
                    }
                }
            }
        }
        .formStyle(.grouped)
        .fileDropTarget(text: form.fileDropText) { url in
            addItemModel.dropFileOnForm(url: url)
        }
    }
}

private struct AddRowAnchor: Hashable {
    let id: String
}

private struct CipherLinkPickerSheet: View {
    @Environment(DialogsModel.self) private var dialogsModel

    var body: some View {
        ModalSheet(
            title: L10n.cipherLinkPickerTitle,
            width: 480,
            height: 560,
            detents: [.large],
            dismissLabel: L10n.cancel
        ) {
            if let snapshot = dialogsModel.cipherLinkPicker {
                CipherLinkPickerList(
                    query: snapshot.query,
                    queryRevision: snapshot.queryRevision,
                    items: snapshot.items,
                    emptyText: L10n.itemsEmptyLabel,
                    setQuery: dialogsModel.setCipherLinkPickerQuery,
                    select: { dialogsModel.selectCipherLinkPickerItem(id: $0) }
                )
            }
        }
    }
}
