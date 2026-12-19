import SwiftUI

extension View {
    func editorDiscardConfirmation(
        id: String?,
        answer: @escaping (String, Bool) -> Void
    ) -> some View {
        // Keep Cancel visible on every device. A confirmation popover can
        // hide it and leave only the destructive action onscreen.
        alert(
            L10n.editorDiscardTitle,
            isPresented: Binding(get: { id != nil }, set: { _ in }),
            presenting: id
        ) { request in
            Button(L10n.cancel, role: .cancel) { answer(request, false) }
            Button(L10n.editorDiscardAction, role: .destructive) { answer(request, true) }
        } message: { _ in
            Text(L10n.editorDiscardMessage)
        }
    }
}
