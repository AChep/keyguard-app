import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class VaultSessionModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    func start() {
        startObservation(\.fido2Subscription, into: \.fido2Phase, observe: core.auth.observeFido2Prompt)
        startObservation(\.statusSubscription) { deliver in
            BridgeObservation(
                core.app.observeStatus { status in
                    deliver { $0.applyStatus(status: status) }
                })
        }
        // First-run onboarding: observed app-wide (not per-screen) so the root
        // banner reflects it the moment the vault unlocks and survives navigation.
        startObservation(\.onboardingSubscription) { deliver in
            BridgeObservation(
                core.app.observeOnboarding { hasOnboarded in
                    deliver { $0.hasOnboarded = hasOnboarded.boolValue }
                })
        }
        startObservation(\.unlockSubscription) { deliver in
            BridgeObservation(
                core.auth.observeUnlockOptions { snapshot in
                    deliver { $0.applyUnlock(unlock: snapshot) }
                })
        }

    }

    private(set) var status: VaultStatus = .loading

    private(set) var unlockIsLoading = false

    private(set) var unlockHasBiometric = false

    private(set) var unlockHasYubiKey = false
    private(set) var waitingForYubiKey = false

    func cancelYubiKeyPrompt() { core.auth.cancelYubiKeyPrompt() }

    private(set) var unlockHasFido2 = false
    private(set) var fido2Phase: Fido2PromptPhase = .hidden
    @ObservationIgnored private var fido2Subscription: BridgeObservation?

    func submitFido2Pin(_ pin: String) { core.auth.submitFido2Pin(pin: pin) }
    func cancelFido2Prompt() { core.auth.cancelFido2Prompt() }
    func triggerUnlockFido2() { core.auth.triggerUnlockFido2() }

    private(set) var unlockLockReason: String?

    /// Destructive recovery actions for a forgotten password.
    private(set) var unlockActions: [UnlockActionSnapshot] = []

    /// Unlock action awaiting confirmation from the macOS Vault menu.
    var pendingUnlockAction: UnlockActionSnapshot?

    private(set) var hasOnboarded: Bool = true

    @ObservationIgnored private var statusSubscription: BridgeObservation?

    @ObservationIgnored private var onboardingSubscription: BridgeObservation?

    @ObservationIgnored private var unlockSubscription: BridgeObservation?

    func makeUnlockSession() -> MasterPasswordSession { core.auth.makeUnlockSession() }

    func makeSetupSession() -> MasterPasswordSession { core.auth.makeSetupSession() }

    func triggerUnlockBiometric() {
        core.auth.triggerUnlockBiometric()
    }

    private var unlockScreenVisibleCount = 0

    func setUnlockScreenVisible(_ visible: Bool) {
        let was = unlockScreenVisibleCount > 0
        unlockScreenVisibleCount = max(0, unlockScreenVisibleCount + (visible ? 1 : -1))
        let now = unlockScreenVisibleCount > 0
        if was != now { core.auth.setUnlockScreenVisible(visible: now) }
    }

    /// Invokes an unlock-screen escape-hatch action (e.g. "Erase data"). Destructive:
    /// the caller confirms first.
    func invokeUnlockAction(_ id: String) {
        core.auth.invokeUnlockAction(id: id)
    }

    /// The shared producer emits a prompt that the registered native transmitter resolves.
    func triggerUnlockYubiKey() {
        core.auth.triggerUnlockYubiKey()
    }

    /// The shared producer flips the observed status to `.locked`, which every scene
    /// reacts to.
    func lockVault() {
        core.app.lockVault()
    }

    func markOnboarded() {
        core.app.markOnboarded()
    }

    private func applyUnlock(unlock snapshot: UnlockOptionsSnapshot) {
        unlockIsLoading = snapshot.isLoading
        unlockHasBiometric = snapshot.hasBiometric
        unlockHasYubiKey = snapshot.hasYubiKey
        waitingForYubiKey = snapshot.waitingForYubiKey
        unlockHasFido2 = snapshot.hasFido2
        unlockLockReason = snapshot.lockReason
        unlockActions = snapshot.actions
    }

    private func applyStatus(status: KeyguardVaultStatus) {
        if status == KeyguardVaultStatus.needsCreate {
            self.status = .needsCreate
        } else if status == KeyguardVaultStatus.locked {
            self.status = .locked
        } else if status == KeyguardVaultStatus.unlocked {
            self.status = .unlocked
        } else {
            self.status = .loading
        }
    }
}
