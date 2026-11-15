import SwiftUI
import KeyguardShared

struct SendDetailScreen: View {
    @State private var model: SendDetailModel
    let target: ItemDetailTarget
    var showsNavigationTitle: Bool

    init(
        target: ItemDetailTarget,
        showsNavigationTitle: Bool = false,
        makeSession: @escaping (ItemDetailTarget) -> SendDetailSession
    ) {
        self.target = target
        self.showsNavigationTitle = showsNavigationTitle
        _model = State(wrappedValue: .sendDetail { makeSession($0) })
    }

    var body: some View {
        DetailSessionContent(model: model, target: target) { frame, perform in
            #if os(macOS)
            if showsNavigationTitle {
                detailContent(frame, perform: perform)
                    .navigationTitle(frame.detail.title.isEmpty ? L10n.untitled : frame.detail.title)
            } else {
                detailContent(frame, perform: perform)
            }
            #else
            detailContent(frame, perform: perform)
            #endif
        }
    }

    private func detailContent(
        _ frame: SendDetailFrame,
        perform: SessionActions<any SendDetailSessionSource>
    ) -> some View {
        SendDetailView(
            detail: frame.detail,
            invoke: { id in perform { $0.invokeAction(id: id) } },
            copy: { perform { $0.sendCopy() } },
            share: { perform { $0.sendShare() } },
            edit: { perform { $0.sendEdit() } },
            totpProvider: { [totp = frame.totp, sendId = frame.detail.sendId] rowId in
                totp.state(itemId: sendId, rowId: rowId)
            }
        )
    }
}
