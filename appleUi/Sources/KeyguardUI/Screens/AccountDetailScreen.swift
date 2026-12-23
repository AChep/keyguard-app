import SwiftUI
import KeyguardShared

struct AccountDetailScreen: View {
    @State private var model: DetailSessionModel<String, AccountDetailSnapshot, AccountDetailSession>
    @State private var sheets: AccountRepairSheets
    let accountId: String

    init(accountId: String, makeSession: @escaping (String) -> AccountDetailSession) {
        self.accountId = accountId
        let sheets = AccountRepairSheets()
        _sheets = State(wrappedValue: sheets)
        _model = State(
            wrappedValue: DetailSessionModel(
                makeSession: makeSession,
                subscribe: { session, onChange in
                    let settings = session.settingsSheets.map { RemoteSettingsModel(source: $0) }
                    sheets.model = settings
                    return BridgeObservation(
                        session.observe(
                            onWebDavChange: { settings?.receiveWebDav($0) },
                            onS3Change: { settings?.receiveS3($0) },
                            onGoogleDriveChange: { settings?.receiveGoogleDrive($0) },
                            onChange: onChange
                        )
                    )
                }
            ))
    }

    var body: some View {
        DetailSessionContent(model: model, target: accountId) { detail, perform in
            AccountDetailView(
                detail: detail,
                invoke: { id in perform { $0.invokeAction(id: id) } }
            )
        }
        .remoteSettingsSheets(sheets.model)
    }
}

@MainActor
@Observable
private final class AccountRepairSheets {
    var model: RemoteSettingsModel?
}
