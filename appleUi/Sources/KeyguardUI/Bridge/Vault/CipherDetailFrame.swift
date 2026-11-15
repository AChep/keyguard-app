import Foundation
import KeyguardShared

typealias CipherDetailModel = DetailSessionModel<ItemDetailTarget, CipherDetailFrame, any CipherDetailSessionSource>

/// One cipher detail frame. TOTP ticks update [totp] in place, so they re-render the code rows only.
struct CipherDetailFrame {
    let detail: VaultDetailSnapshot
    let totp: DetailTotpState<VaultDetailTotpSnapshot>
}

extension DetailSessionModel
where Target == ItemDetailTarget, Snapshot == CipherDetailFrame, Session == any CipherDetailSessionSource {
    static func cipherDetail(core: KeyguardCore) -> CipherDetailModel {
        cipherDetail { core.vault.makeCipherDetailSession(itemId: $0.itemId, accountId: $0.accountId) }
    }

    static func cipherDetail(
        makeSession: @escaping (ItemDetailTarget) -> any CipherDetailSessionSource
    ) -> CipherDetailModel {
        CipherDetailModel(makeSession: makeSession) { session, onChange in
            let totp = DetailTotpState<VaultDetailTotpSnapshot>(itemId: \.cipherId, states: \.states)
            return session.subscribe(
                onChange: { onChange(CipherDetailFrame(detail: $0, totp: totp)) },
                onTotpChange: { value in Task { @MainActor in totp.value = value } }
            )
        }
    }
}
