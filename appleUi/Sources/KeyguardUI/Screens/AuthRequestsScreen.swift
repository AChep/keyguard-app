import SwiftUI
import KeyguardShared

/// The pending access requests of a Bitwarden account; a request opens its details.
struct AuthRequestsScreen: View {
    @State private var model: AuthRequestModel

    init(accountId: String, makeModel: (String) -> AuthRequestModel) {
        _model = State(initialValue: makeModel(accountId))
    }

    var body: some View {
        AuthRequestContent(model: model, emptyText: L10n.authRequestsEmptyLabel)
            .navigationTitle(L10n.authRequestsTitle)
            #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
            #endif
            .onAppear { model.start() }
    }
}
