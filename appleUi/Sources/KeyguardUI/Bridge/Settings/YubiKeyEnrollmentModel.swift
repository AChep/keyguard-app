import KeyguardShared
import Observation

/// Each Security screen owns its prompts and the one device operation it started.
@MainActor
@Observable
final class YubiKeyEnrollmentModel: SnapshotObserving {
    private var operation: BridgeObservation?
    var isBusy: Bool { operation != nil }
    var confirmation: (slot: Int, configured: Bool)?
    var error: YubiKeyEnrollmentErrorSnapshot?

    func inspect(
        slot: Int,
        start: (@escaping (Bool?, YubiKeyEnrollmentErrorSnapshot?) -> Void) -> BridgeObservation
    ) {
        startObservation(\.operation) { deliver in
            start { configured, error in
                deliver { model in
                    model.operation = nil
                    model.error = error
                    if let configured { model.confirmation = (slot, configured) }
                }
            }
        }
    }

    func update(start: (@escaping (YubiKeyEnrollmentErrorSnapshot?) -> Void) -> BridgeObservation) {
        startObservation(\.operation) { deliver in
            start { error in
                deliver { model in
                    model.operation = nil
                    model.error = error
                }
            }
        }
    }

    func stop() {
        stopObservation(\.operation)
        confirmation = nil
        error = nil
    }
}
