import Foundation
import Observation
import KeyguardShared

/// One process-wide agent; screen subscriptions are shared by all open windows.
@MainActor
@Observable
final class GpgAgentModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    private(set) var gpgAgentRequests: [GpgAgentRequestSnapshot] = []
    private(set) var gpgAgentStatus = GpgAgentStatusSnapshot.companion.empty
    private(set) var gpgAgentSettings = GpgAgentSettingsSnapshot.companion.empty
    private(set) var gpgAgentHistory = GpgAgentHistorySnapshot.companion.empty

    @ObservationIgnored private var requestsSubscription: BridgeObservation?
    @ObservationIgnored private var statusSubscription: BridgeObservation?
    @ObservationIgnored private var settingsSubscription: BridgeObservation?
    @ObservationIgnored private var historySubscription: BridgeObservation?
    @ObservationIgnored private let settingsObservation = SharedObservation()
    @ObservationIgnored private let historyObservation = SharedObservation()

    func startGpgAgentObservation() {
        startObservation(\.requestsSubscription, into: \.gpgAgentRequests, observe: core.agents.observeGpgAgentRequests)
        startObservation(\.statusSubscription, into: \.gpgAgentStatus, observe: core.agents.observeGpgAgentStatus)
    }

    func setGpgAgentEnabled(_ value: Bool) {
        core.agents.setGpgAgentEnabled(value: value)
    }

    func retryGpgAgent() {
        core.agents.retryGpgAgent()
    }

    func startGpgAgentSettingsObservation() {
        settingsObservation.acquire {
            sharedSnapshotObservation(
                \.settingsSubscription, into: \.gpgAgentSettings, empty: GpgAgentSettingsSnapshot.companion.empty,
                observe: core.agents.observeGpgAgentSettings)
        }
    }

    func stopGpgAgentSettingsObservation() {
        settingsObservation.release()
    }

    func setGpgAgentApprovalWindow(optionId: String) {
        core.agents.setGpgAgentApprovalWindow(optionId: optionId)
    }

    func setGpgAgentApprovalTimeout(optionId: String) {
        core.agents.setGpgAgentApprovalTimeout(optionId: optionId)
    }

    func setGpgAgentApprovalCachePolicy(optionId: String) {
        core.agents.setGpgAgentApprovalCachePolicy(optionId: optionId)
    }

    func setGpgAgentDisplayKeyNames(_ value: Bool) {
        core.agents.setGpgAgentDisplayKeyNames(value: value)
    }

    func makeFiltersSession() -> AgentFiltersSession {
        core.agents.makeGpgAgentFiltersSession()
    }

    func resolveGpgAgentRequest(id: String, approved: Bool) {
        core.agents.resolveGpgAgentRequest(id: id, approved: approved)
    }

    func startGpgAgentHistoryObservation() {
        historyObservation.acquire {
            sharedSnapshotObservation(
                \.historySubscription, into: \.gpgAgentHistory, empty: GpgAgentHistorySnapshot.companion.empty,
                observe: core.agents.observeGpgAgentHistory)
        }
    }

    func stopGpgAgentHistoryObservation() {
        historyObservation.release()
    }

    /// The history view obtains confirmation before invoking this action.
    func clearGpgAgentHistory() { core.agents.clearGpgAgentHistory() }
}
