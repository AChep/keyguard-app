import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class AutofillSettingsModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    /// Only live while the AutoFill settings screen is on screen.
    private(set) var autofillSettings: AutofillSettingsSnapshot = AutofillSettingsSnapshot.companion.empty

    @ObservationIgnored private let autofillSettingsObservation = SharedObservation()

    @ObservationIgnored private var autofillSettingsSubscription: BridgeObservation?

    func startAutofillSettingsObservation() {
        autofillSettingsObservation.acquire {
            sharedSnapshotObservation(
                \.autofillSettingsSubscription, into: \.autofillSettings,
                empty: AutofillSettingsSnapshot.companion.empty,
                observe: core.settings.observeAutofillSettings)
        }
    }

    func stopAutofillSettingsObservation() {
        autofillSettingsObservation.release()
    }

    func setAutofillCopyTotp(_ value: Bool) { core.settings.setAutofillCopyTotp(value: value) }

    func setAutofillSaveRequest(_ value: Bool) { core.settings.setAutofillSaveRequest(value: value) }

    func setAutofillSaveUri(_ value: Bool) { core.settings.setAutofillSaveUri(value: value) }

    func setAutofillDefaultMatchDetection(_ optionId: String) {
        core.settings.setAutofillDefaultMatchDetection(optionId: optionId)
    }
}
