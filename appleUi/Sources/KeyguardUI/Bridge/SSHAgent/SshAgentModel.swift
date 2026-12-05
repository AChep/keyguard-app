import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class SshAgentModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    /// Pending per-sign approval requests.
    private(set) var sshAgentRequests: [SshAgentRequestSnapshot] = []

    private(set) var sshAgentStatus: SshAgentStatusSnapshot = SshAgentStatusSnapshot.companion.empty

    /// Only live while the Developer settings screen is on screen.
    private(set) var sshAgentSettings: SshAgentSettingsSnapshot = SshAgentSettingsSnapshot.companion.empty

    @ObservationIgnored private var sshRequestsSubscription: BridgeObservation?

    @ObservationIgnored private var sshStatusSubscription: BridgeObservation?

    @ObservationIgnored private let sshAgentSettingsObservation = SharedObservation()

    @ObservationIgnored private var sshAgentSettingsSubscription: BridgeObservation?

    /// Call once so approval prompts can be shown.
    func startSshAgentObservation() {
        startObservation(
            \.sshRequestsSubscription, into: \.sshAgentRequests, observe: core.agents.observeSshAgentRequests)
        startObservation(\.sshStatusSubscription, into: \.sshAgentStatus, observe: core.agents.observeSshAgentStatus)
    }

    /// Persists the shared "SSH agent" preference; an app-level applier starts or stops
    /// the agent in response.
    func setSshAgentEnabled(_ value: Bool) {
        core.agents.setSshAgentEnabled(value: value)
    }

    /// Call when the Developer settings screen appears; balance with
    /// `stopSshAgentSettingsObservation()`.
    func startSshAgentSettingsObservation() {
        sshAgentSettingsObservation.acquire {
            sharedSnapshotObservation(
                \.sshAgentSettingsSubscription, into: \.sshAgentSettings,
                empty: SshAgentSettingsSnapshot.companion.empty,
                observe: core.agents.observeSshAgentSettings)
        }
    }

    func stopSshAgentSettingsObservation() {
        sshAgentSettingsObservation.release()
    }

    func setSshAgentApprovalWindow(optionId: String) {
        core.agents.setSshAgentApprovalWindow(optionId: optionId)
    }

    func setSshAgentApprovalTimeout(optionId: String) {
        core.agents.setSshAgentApprovalTimeout(optionId: optionId)
    }

    func setAgentHistoryRetention(optionId: String) {
        core.agents.setAgentHistoryRetention(optionId: optionId)
    }

    func setSshAgentDisplayKeyNames(_ value: Bool) {
        core.agents.setSshAgentDisplayKeyNames(value: value)
    }

    func makeFiltersSession() -> AgentFiltersSession {
        core.agents.makeSshAgentFiltersSession()
    }

    func resolveSshAgentRequest(id: String, approved: Bool) {
        core.agents.resolveSshAgentRequest(id: id, approved: approved)
    }

    func makeHistorySession(target: SshAgentHistoryTarget) -> SshAgentHistorySession {
        core.agents.makeSshAgentHistorySession(cipherId: target.cipherId)
    }
}
