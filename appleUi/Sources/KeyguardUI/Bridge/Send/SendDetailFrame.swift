import KeyguardShared

typealias SendDetailModel = DetailSessionModel<ItemDetailTarget, SendDetailFrame, any SendDetailSessionSource>

/// The Send's detail stays unchanged while its observable badge channel ticks.
struct SendDetailFrame {
    let detail: SendDetailSnapshot
    let totp: DetailTotpState<SendDetailTotpSnapshot>
}

extension DetailSessionModel
where Target == ItemDetailTarget, Snapshot == SendDetailFrame, Session == any SendDetailSessionSource {
    static func sendDetail(
        makeSession: @escaping (ItemDetailTarget) -> any SendDetailSessionSource
    ) -> SendDetailModel {
        SendDetailModel(makeSession: makeSession) { session, onChange in
            let totp = DetailTotpState<SendDetailTotpSnapshot>(itemId: \.sendId, states: \.states)
            return session.subscribe(
                onChange: { onChange(SendDetailFrame(detail: $0, totp: totp)) },
                onTotpChange: { value in Task { @MainActor in totp.value = value } }
            )
        }
    }
}
