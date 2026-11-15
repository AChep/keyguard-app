import KeyguardShared

/// The session boundary permits observation tests without opening a vault.
@MainActor
protocol SendDetailSessionSource: AnyObject {
    func subscribe(
        onChange: @escaping (SendDetailSnapshot) -> Void,
        onTotpChange: @escaping (SendDetailTotpSnapshot?) -> Void
    ) -> BridgeObservation
    func invokeAction(id: String)
    func sendCopy()
    func sendShare()
    func sendEdit()
}

extension SendDetailSession: SendDetailSessionSource {
    func subscribe(
        onChange: @escaping (SendDetailSnapshot) -> Void,
        onTotpChange: @escaping (SendDetailTotpSnapshot?) -> Void
    ) -> BridgeObservation {
        BridgeObservation(observe(onChange: onChange, onTotpChange: onTotpChange))
    }
}
