import SwiftUI
import KeyguardShared

struct EditorNotice: View {
    @Environment(AddFormModel.self) private var addItemModel

    @ViewBuilder
    var body: some View {
        if let editor = addItemModel.addForm.editor {
            if let draft = editor.restoredDraft {
                let updatedAt = Date(timeIntervalSince1970: Double(draft.updatedAtMillis) / 1000)
                Section {
                    let heading = HStack(spacing: 12) {
                        Image(systemName: "clock.arrow.circlepath")
                            .font(.title2)
                            .foregroundStyle(.tint)
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L10n.editorDraftTitle).font(.body)
                            TimelineView(.periodic(from: updatedAt, by: 60)) { context in
                                let time = relativeTimeShort(since: updatedAt, now: context.date)
                                Text(L10n.editorDraftUpdated(time))
                                    .font(.subheadline)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    .accessibilityElement(children: .combine)
                    let action = Group {
                        if editor.discardingDraft {
                            ProgressView(L10n.editorDraftDiscarding)
                        } else {
                            Button(
                                L10n.editorDraftDiscard, role: .destructive, action: addItemModel.requestDraftDiscard
                            )
                            .buttonStyle(.bordered)
                            .buttonBorderShape(.capsule)
                            .disabled(!draft.canDiscard)
                        }
                    }
                    ViewThatFits(in: .horizontal) {
                        HStack {
                            heading
                            Spacer(minLength: 8)
                            action
                        }
                        VStack(alignment: .leading, spacing: 8) {
                            heading
                            action
                        }
                    }
                    if draft.reselectFiles {
                        Label(L10n.editorDraftReselectFiles, systemImage: "paperclip")
                            .font(.subheadline)
                    }
                }
            }
            if editor.canRetry {
                Section {
                    Text(L10n.editorReadError)
                    Button(L10n.retry, action: addItemModel.retryEditorRead)
                }
            } else if editor.unavailable {
                Section { Text(L10n.editorUnavailable) }
            } else if editor.canSaveAsNew {
                Section { Text(L10n.editorDeleted) }
            } else if let token = editor.reviewToken {
                Section {
                    Text(L10n.editorChanged)
                    Button(L10n.editorReviewCount(Int(editor.reviewCount))) {
                        addItemModel.openEditorReview(token: token)
                    }
                }
            } else if editor.saveAgain || editor.alreadyCurrent {
                Section { Text(editor.saveAgain ? L10n.editorSaveInterrupted : L10n.editorAlreadyCurrent) }
            }
        }
    }
}

struct AddMergeSection: View {
    @Environment(AddFormModel.self) private var addItemModel
    let merge: AddMergeSnapshot

    var body: some View {
        Group {
            ForEach(merge.sources, id: \.id) { source in
                Label(source.title, systemImage: "doc.on.doc")
                    .font(.subheadline)
            }
            if let note = merge.note, !note.isEmpty {
                Label(note, systemImage: "info.circle")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Picker(
                L10n.additemHeaderMergeTitle,
                selection: Binding(
                    get: { merge.actions.first(where: { $0.selected })?.id ?? "" },
                    set: { addItemModel.invokeAddAction(id: $0) }
                )
            ) {
                ForEach(merge.actions, id: \.id) { action in
                    Text(action.title).tag(action.id)
                }
            }
            .pickerStyle(.menu)
            .disabled(!merge.canChange)
        }
    }
}

struct AddFormAction: View {
    @Environment(AddFormModel.self) private var addItemModel
    let action: AddActionSnapshot

    var body: some View {
        if action.toggle {
            Toggle(
                isOn: Binding(
                    get: { action.selected },
                    set: { addItemModel.setAddSwitch(id: action.id, value: $0) }
                )
            ) {
                Text(action.title)
                if let text = action.text {
                    Text(text).font(.caption).foregroundStyle(.secondary)
                }
            }
        } else {
            Button(action.title, role: action.danger ? .destructive : nil) {
                addItemModel.invokeAddAction(id: action.id)
            }
        }
    }
}

/// Resolve against the current rows. An access-mode change can retire a field while the sheet closes.
struct EditorValidationTarget {
    let rowID: String
    let focusID: String?

    init?(id: String, items: [AddItemSnapshot]) {
        guard let row = items.first(where: { $0.id == id && $0.kind != .section }) else { return nil }
        rowID = row.id
        focusID = row.fields.first(where: { $0.field.editable })?.id
    }
}

struct EditorValidationSheet: View {
    let errors: [EditorValidationIssueSnapshot]
    let choose: (String?) -> Void

    var body: some View {
        ModalSheet(
            title: L10n.editorValidationTitle,
            width: 440,
            height: errors.count == 1 ? 220 : 320,
            detents: [.medium, .large],
            onDismiss: { choose(nil) }
        ) {
            List(Array(errors.enumerated()), id: \.offset) { _, issue in
                if let id = issue.fieldId {
                    Button {
                        choose(id)
                    } label: {
                        HStack {
                            description(issue)
                            Spacer()
                            Image(systemName: "chevron.forward")
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(.secondary)
                                .accessibilityHidden(true)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                } else {
                    description(issue)
                }
            }
            #if os(iOS)
            .contentMargins(.top, 8, for: .scrollContent)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                // The full action label crowds out the title in the phone toolbar.
                if let first = firstField {
                    WizardPrimaryButton(action: { choose(first) }) {
                        Text(L10n.editorGoToFirstError)
                    }
                    .padding()
                    .background(.bar)
                }
            }
            #endif
        } actions: {
            #if os(macOS)
            if let first = firstField {
                Button(L10n.editorGoToFirstError) { choose(first) }
                    .keyboardShortcut(.defaultAction)
            }
            #endif
        }
    }

    private var firstField: String? {
        errors.lazy.compactMap(\.fieldId).first
    }

    private func description(_ issue: EditorValidationIssueSnapshot) -> some View {
        Label {
            VStack(alignment: .leading, spacing: 2) {
                Text(issue.label).font(.headline)
                Text(issue.message).font(.subheadline).foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        } icon: {
            // The sheet lists errors only; warnings stay next to their fields.
            Image(systemName: "exclamationmark.circle.fill")
                .foregroundStyle(.red)
                .accessibilityHidden(true)
        }
        .frame(minHeight: 44)
        .accessibilityElement(children: .combine)
    }
}
