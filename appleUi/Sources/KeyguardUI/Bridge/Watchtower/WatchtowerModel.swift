import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class WatchtowerModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    func makeSession() -> WatchtowerSession { core.watchtower.makeWatchtowerSession() }

    /// Only live while the Watchtower settings screen is on screen.
    private(set) var watchtowerSettings: WatchtowerSettingsSnapshot = WatchtowerSettingsSnapshot.companion.empty

    @ObservationIgnored private let watchtowerSettingsObservation = SharedObservation()

    @ObservationIgnored private var watchtowerSettingsSubscription: BridgeObservation?

    /// Call when the Watchtower settings screen appears; balance with
    /// `stopWatchtowerSettingsObservation()`.
    func startWatchtowerSettingsObservation() {
        watchtowerSettingsObservation.acquire {
            sharedSnapshotObservation(
                \.watchtowerSettingsSubscription, into: \.watchtowerSettings,
                empty: WatchtowerSettingsSnapshot.companion.empty,
                observe: core.watchtower.observeWatchtowerSettings)
        }
    }

    func stopWatchtowerSettingsObservation() {
        watchtowerSettingsObservation.release()
    }

    func setCheckPwnedPasswords(_ value: Bool) { core.watchtower.setCheckPwnedPasswords(value: value) }

    func setCheckPwnedServices(_ value: Bool) { core.watchtower.setCheckPwnedServices(value: value) }

    func setCheckTwoFa(_ value: Bool) { core.watchtower.setCheckTwoFa(value: value) }

    func setCheckPasskeys(_ value: Bool) { core.watchtower.setCheckPasskeys(value: value) }

    func setCheckPinPasswords(_ value: Bool) { core.watchtower.setCheckPinPasswords(value: value) }

    func isValidHibpApiToken(_ token: String) -> Bool { core.watchtower.isValidHibpApiToken(token: token) }

    func setHibpApiToken(_ token: String) -> Bool {
        guard isValidHibpApiToken(token) else { return false }
        core.watchtower.setHibpApiToken(token: token)
        return true
    }

}
