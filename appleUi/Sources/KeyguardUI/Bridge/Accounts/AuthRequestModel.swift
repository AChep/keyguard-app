import Foundation
import Observation
import KeyguardShared

@MainActor
protocol AuthRequestSource: AnyObject {
    func subscribe(
        onChange: @escaping (AuthRequestScreenSnapshot) -> Void,
        onClose: @escaping () -> Void
    ) -> BridgeObservation
    func invokeAction(id: String)
    func close()
}

extension AuthRequestSession: AuthRequestSource {
    func subscribe(
        onChange: @escaping (AuthRequestScreenSnapshot) -> Void,
        onClose: @escaping () -> Void
    ) -> BridgeObservation {
        BridgeObservation(observe(onChange: onChange, onClose: onClose))
    }
}

/// The pending access requests of an account, or one request to answer. The session lives
/// as long as the screen, so an answer in flight survives a tab switch.
@MainActor
@Observable
final class AuthRequestModel {
    private let session: any AuthRequestSource
    private(set) var snapshot: AuthRequestScreenSnapshot = AuthRequestScreenSnapshot.companion.empty
    /// The request was answered or the vault locked; the screen dismisses itself.
    private(set) var finished = false
    @ObservationIgnored private let lifetime: BridgeObservation
    @ObservationIgnored private var observation: BridgeObservation?
    @ObservationIgnored private var closed = false

    init(session: any AuthRequestSource) {
        self.session = session
        lifetime = BridgeObservation(cancel: { session.close() })
    }

    func start() {
        guard observation == nil, !closed else { return }
        let subscription = session.subscribe(
            onChange: { [weak self] snapshot in
                guard let self, !self.closed else { return }
                self.snapshot = snapshot
            },
            onClose: { [weak self] in
                guard let self, !self.closed else { return }
                self.finished = true
                self.close()
            }
        )
        if closed { subscription.cancel() } else { observation = subscription }
    }

    func invokeAction(_ id: String) { if !closed { session.invokeAction(id: id) } }

    /// Loads the requests from the server again, if the screen offers it.
    func reload() {
        if let id = snapshot.reloadActionId { invokeAction(id) }
    }

    /// Keeps the last snapshot, so the screen does not flash empty while it dismisses.
    func close() {
        guard !closed else { return }
        closed = true
        observation?.cancel()
        observation = nil
        lifetime.cancel()
    }
}
