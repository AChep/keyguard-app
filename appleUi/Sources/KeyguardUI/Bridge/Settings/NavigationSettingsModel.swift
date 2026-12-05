import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class NavigationSettingsModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    /// Only live while the "Navigation items" settings screen is on screen.
    private(set) var navItemsSettings: NavItemsSettingsSnapshot = NavItemsSettingsSnapshot.companion.empty

    @ObservationIgnored private let navItemsSettingsObservation = SharedObservation()

    @ObservationIgnored private var navItemsSettingsSubscription: BridgeObservation?

    func startNavItemsSettingsObservation() {
        navItemsSettingsObservation.acquire {
            sharedSnapshotObservation(
                \.navItemsSettingsSubscription, into: \.navItemsSettings,
                empty: NavItemsSettingsSnapshot.companion.empty,
                observe: core.settings.observeNavItemsSettings)
        }
    }

    func stopNavItemsSettingsObservation() {
        navItemsSettingsObservation.release()
    }

    func toggleNavItemVisibility(key: String) { core.settings.toggleNavItemVisibility(key: key) }

    func moveNavItemUp(key: String) { core.settings.moveNavItemUp(key: key) }

    func moveNavItemDown(key: String) { core.settings.moveNavItemDown(key: key) }

    func removeNavItem(key: String) { core.settings.removeNavItem(key: key) }

    func addNavItem(key: String) { core.settings.addNavItem(key: key) }

    /// Commits a drag-reorder; `keys` is the full row order the user dropped.
    func reorderNavItems(keys: [String]) { core.settings.reorderNavItems(keys: keys) }

    /// Fires the reset flow (native confirmation dialog, then defaults).
    func resetNavItems() { core.settings.resetNavItems() }
}
