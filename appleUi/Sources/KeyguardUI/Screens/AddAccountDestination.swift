import SwiftUI

struct AddAccountDestination: View {
    @Environment(AccountLoginModel.self) private var factory
    @Environment(\.dismiss) private var dismiss

    let kind: AddAccountKind
    var requestId: String? = nil
    let presentation: FormPresentation<AccountLoginForm>

    private var hasUnsavedChanges: Bool { presentation.model?.hasUnsavedChanges ?? false }

    private func requestExit() {
        let close = { [dismiss] in dismiss() }
        if let model = presentation.model {
            model.requestExit(onApproved: close)
        } else {
            close()
        }
    }

    var body: some View {
        Group {
            switch presentation.model {
            case .bitwarden(let model):
                if model.startsWithSso {
                    BitwardenSsoView().environment(model)
                } else {
                    BitwardenLoginView().environment(model)
                }
            case .keepass(let model): KeePassLoginView().environment(model)
            case nil: LoadingIndicator()
            }
        }
        .editorSheetExit(active: requestId != nil, dirty: hasUnsavedChanges, onAttempt: requestExit)
        .navigationBarBackButtonHidden(hasUnsavedChanges)
        .toolbar {
            if requestId != nil || hasUnsavedChanges {
                ToolbarItem(placement: .cancellationAction) {
                    Button(L10n.cancel, action: requestExit)
                }
            }
        }
        .editorDiscardConfirmation(id: presentation.model?.exitId) { id, discard in
            presentation.model?.answerExit(id: id, discard: discard)
        }
        .onAppear { presentation.start { factory.makeForm(kind: kind, requestId: requestId) } }
    }
}
