import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class SecuritySettingsModel: SnapshotObserving {
    /// The challenge-response slot most YubiKeys use.
    nonisolated static let defaultYubiKeySlot = 2

    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    /// Only live while the Security settings screen is on screen.
    private(set) var securitySettings: SecuritySettingsSnapshot = SecuritySettingsSnapshot.companion.empty

    @ObservationIgnored private let securitySettingsObservation = SharedObservation()

    @ObservationIgnored private var securitySettingsSubscription: BridgeObservation?

    func startSecuritySettingsObservation() {
        securitySettingsObservation.acquire {
            sharedSnapshotObservation(
                \.securitySettingsSubscription, into: \.securitySettings,
                empty: SecuritySettingsSnapshot.companion.empty,
                observe: core.settings.observeSecuritySettings)
        }
    }

    func stopSecuritySettingsObservation() {
        securitySettingsObservation.release()
    }

    func setVaultPersist(_ value: Bool) { core.settings.setVaultPersist(value: value) }

    func setVaultLockAfterReboot(_ value: Bool) { core.settings.setVaultLockAfterReboot(value: value) }

    func setVaultLockTimeout(_ optionId: String) { core.settings.setVaultLockTimeout(optionId: optionId) }

    func setClipboardAutoClear(_ optionId: String) { core.settings.setClipboardAutoClear(optionId: optionId) }

    func setGeneratorHistoryRetention(_ optionId: String) {
        core.settings.setGeneratorHistoryRetention(optionId: optionId)
    }

    func setConcealFields(_ value: Bool) { core.settings.setConcealFields(value: value) }

    func setWebsiteIcons(_ value: Bool) { core.settings.setWebsiteIcons(value: value) }

    func setGravatar(_ value: Bool) { core.settings.setGravatar(value: value) }

    /// Enabling shows the system Touch ID sheet before the setting persists;
    /// a cancelled prompt leaves the toggle off (the snapshot re-emits).
    func setBiometricUnlock(_ value: Bool) { core.settings.setBiometricUnlock(value: value) }

    func setAutoUnlockMethod(_ value: String) { core.settings.setAutoUnlockMethod(value: value) }

    func setAutoUnlockFallback(_ value: Bool) { core.settings.setAutoUnlockFallback(value: value) }

    func setBiometricTimeout(_ optionId: String) { core.settings.setBiometricTimeout(optionId: optionId) }

    func setFido2Unlock(_ value: Bool) { core.auth.setFido2Unlock(value: value) }

    func copyYubiKeyErrorDetails(_ error: YubiKeyEnrollmentErrorSnapshot) {
        core.auth.doCopyYubiKeyErrorDetails(error: error)
    }

    func setYubiKeyUnlock(
        _ value: Bool, slot: Int, provision: Bool, overwrite: Bool,
        onResult: @escaping (YubiKeyEnrollmentErrorSnapshot?) -> Void
    ) -> KeyguardCancellable {
        core.auth.setYubiKeyUnlock(
            value: value, slot: Int32(slot), provision: provision, overwrite: overwrite, onResult: onResult)
    }

    func inspectYubiKeySlot(
        _ slot: Int, onResult: @escaping (Bool?, YubiKeyEnrollmentErrorSnapshot?) -> Void
    ) -> KeyguardCancellable {
        core.auth.inspectYubiKeySlot(slot: Int32(slot)) { configured, error in
            onResult(configured?.boolValue, error)
        }
    }
}
