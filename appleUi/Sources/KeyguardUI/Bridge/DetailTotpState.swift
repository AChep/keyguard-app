import Observation
import KeyguardShared

/// Keeps countdown ticks separate from the detail frame. Only code rows read this state.
@MainActor
@Observable
final class DetailTotpState<Snapshot> {
    var value: Snapshot?
    private let itemId: KeyPath<Snapshot, String>
    private let states: KeyPath<Snapshot, [String: TotpFieldSnapshot]>

    init(itemId: KeyPath<Snapshot, String>, states: KeyPath<Snapshot, [String: TotpFieldSnapshot]>) {
        self.itemId = itemId
        self.states = states
    }

    /// Row ids repeat across items, so a previous item's badges must never be shown.
    func state(itemId: String, rowId: String) -> TotpFieldSnapshot? {
        guard let value, value[keyPath: self.itemId] == itemId else { return nil }
        return value[keyPath: states][rowId]
    }
}
