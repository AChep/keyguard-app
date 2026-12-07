import SwiftUI
import KeyguardShared

/// One access request to confirm or deny. Dismisses itself once answered or when the vault locks.
struct AuthRequestScreen: View {
    @Environment(\.dismiss) private var dismiss
    @State private var model: AuthRequestModel

    init(accountId: String, requestId: String, makeModel: (String, String) -> AuthRequestModel) {
        _model = State(initialValue: makeModel(accountId, requestId))
    }

    var body: some View {
        AuthRequestContent(model: model)
            .navigationTitle(L10n.authRequestTitle)
            #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
            #endif
            .onAppear { model.start() }
            .onChange(of: model.finished) { _, finished in if finished { dismiss() } }
    }
}
