import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class SettingsModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    private(set) var settings: SettingsListSnapshot = SettingsListSnapshot.companion.empty
    private(set) var searchIndex: SettingsSearchIndex?
    private(set) var searchLoadFailed = false

    private(set) var debugSettings: DebugSettingsSnapshot = DebugSettingsSnapshot.companion.empty

    @ObservationIgnored private let debugSettingsObservation = SharedObservation()

    @ObservationIgnored private var debugSettingsSubscription: BridgeObservation?

    func startDebugSettingsObservation() {
        debugSettingsObservation.acquire {
            sharedSnapshotObservation(
                \.debugSettingsSubscription, into: \.debugSettings, empty: DebugSettingsSnapshot.companion.empty,
                observe: core.settings.observeDebugSettings)
        }
    }

    func stopDebugSettingsObservation() {
        debugSettingsObservation.release()
    }

    func setDebugPremium(_ enabled: Bool) {
        core.settings.setDebugPremium(enabled: enabled)
    }

    /// Refresh localization and device capabilities on each visit to Settings.
    func loadSettings() async {
        searchLoadFailed = false
        let localization = AppLocalization.shared
        do {
            let snapshot = try await core.settings.loadSettingsList()
            guard !Task.isCancelled else { return }
            settings = snapshot
            let index = try await core.settings.loadSettingsSearch(
                categories: snapshot.items,
                biometricTitle: AppleBiometry.current.unlockTitle(bundle: localization.bundle),
                localeIdentifier: localization.locale.identifier
            )
            guard !Task.isCancelled else { return }
            searchIndex = index
        } catch {
            guard !Task.isCancelled else { return }
            searchIndex = nil
            searchLoadFailed = true
        }
    }
}
