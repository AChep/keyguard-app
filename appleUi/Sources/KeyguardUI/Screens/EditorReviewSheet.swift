import SwiftUI
import KeyguardShared

extension EditorStateSnapshot {
    var primaryActionTitle: String {
        if reviewToken != nil { return L10n.editorReview }
        if canSaveAsNew { return L10n.editorSaveAsNew }
        return saveAgain ? L10n.editorSaveAgain : L10n.save
    }
}

/// Read each revision from the live model. Neither choices nor previews survive dismissal.
struct EditorReviewSheet: View {
    @Environment(AddFormModel.self) private var model
    let id: String

    var body: some View {
        if let editor = model.addForm.editor, editor.reviewId == id, let token = editor.reviewToken {
            ModalSheet(
                title: L10n.editorReview,
                height: 500,
                dismissLabel: L10n.cancel,
                onDismiss: { model.cancelEditorReview(id: id) }
            ) {
                List {
                    Text(L10n.editorReviewHint)
                    ForEach(editor.reviewItems, id: \.id) { item in
                        Section {
                            if item.changed {
                                Label(L10n.editorReviewUpdated, systemImage: "exclamationmark.circle")
                                    .foregroundStyle(.orange)
                            }
                            if let explanation = item.explanation {
                                Text(explanation)
                            }
                            if item.canKeep {
                                option(item, token: token, mine: true)
                            }
                            option(item, token: token, mine: false)
                        } header: {
                            Text(item.label).textCase(nil)
                        }
                    }
                }
                #if os(iOS)
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    WizardPrimaryButton(action: { apply(editor) }) {
                        Text(L10n.editorApplyChoices)
                    }
                    .disabled(editor.applyToken == nil)
                    .padding()
                    .background(.bar)
                }
                #endif
            } actions: {
                #if os(macOS)
                Button(L10n.editorApplyChoices) { apply(editor) }
                    .disabled(editor.applyToken == nil)
                #endif
            }
        }
    }

    private func apply(_ editor: EditorStateSnapshot) {
        if let token = editor.applyToken {
            model.applyEditorChoices(token: token)
        }
    }

    private func option(_ item: EditorReviewItemSnapshot, token: String, mine: Bool) -> some View {
        let selected = mine ? item.mineSelected : item.savedSelected
        return Button {
            model.chooseEditorValue(token: token, id: item.id, keepMine: mine)
        } label: {
            HStack(alignment: .firstTextBaseline, spacing: 12) {
                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(selected ? Color.accentColor : .secondary)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(mine ? L10n.editorKeepMine : L10n.editorUseLatest)
                    if item.canKeep {
                        Text((mine ? item.mine : item.saved) ?? L10n.editorReviewHidden)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
