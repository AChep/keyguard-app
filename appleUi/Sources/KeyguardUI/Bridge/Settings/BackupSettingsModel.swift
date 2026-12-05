import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class BackupSettingsModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    /// Only live while the Automatic Backups settings screen is on screen.
    private(set) var backupSettings: BackupSettingsSnapshot = BackupSettingsSnapshot.companion.empty

    @ObservationIgnored private let backupSettingsObservation = SharedObservation()

    @ObservationIgnored private var backupSettingsSubscription: BridgeObservation?

    func startBackupSettingsObservation() {
        backupSettingsObservation.acquire(makeBackupSettingsObservation)
    }

    func stopBackupSettingsObservation() {
        backupSettingsObservation.release()
    }

    func retryBackupSettingsObservation() {
        guard backupSettings.initializationFailed else { return }
        backupSettingsObservation.restart(makeBackupSettingsObservation)
    }

    private func makeBackupSettingsObservation() -> BridgeObservation {
        sharedSnapshotObservation(
            \.backupSettingsSubscription, into: \.backupSettings, empty: BackupSettingsSnapshot.companion.empty,
            observe: core.settings.observeBackupSettings)
    }

    func makeBackupSetupSession() -> BackupSetupSession { core.settings.makeBackupSetupSession() }

    func isValidBackupWebDavURL(_ url: String) -> Bool { core.settings.isValidBackupWebDavUrl(url: url) }

    func triggerBackupNow() { core.settings.triggerBackupNow() }
    func upgradeBackupEncryption() { core.settings.upgradeBackupEncryption() }

    func setBackupRetention(_ maxSnapshots: Int32) { core.settings.setBackupRetention(maxSnapshots: maxSnapshots) }

    func disableBackup() { core.settings.disableBackup() }

    /// Imports a snapshot of the configured backup, asking for the account if there are several.
    func importFromBackup() { core.settings.importFromBackup() }
}
