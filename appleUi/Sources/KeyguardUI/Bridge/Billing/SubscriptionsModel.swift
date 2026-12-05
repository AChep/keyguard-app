import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class SubscriptionsModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    private(set) var subscriptions: SubscriptionsSnapshot = SubscriptionsSnapshot.companion.empty

    @ObservationIgnored private let subscriptionsObservation = SharedObservation()

    @ObservationIgnored private var subscriptionsSubscription: BridgeObservation?

    func startSubscriptionsObservation() {
        subscriptionsObservation.acquire {
            sharedSnapshotObservation(
                \.subscriptionsSubscription, into: \.subscriptions, empty: SubscriptionsSnapshot.companion.empty,
                observe: core.billing.observeSubscriptions)
        }
    }

    func stopSubscriptionsObservation() {
        subscriptionsObservation.release()
    }

    /// Launches the StoreKit purchase flow for a subscription or product id.
    func purchase(id: String) {
        core.billing.purchaseSubscription(id: id)
    }

    /// Restores past purchases (`AppStore.sync()`).
    func restorePurchases() {
        core.billing.restorePurchases()
    }

    func manageSubscriptions() {
        core.billing.manageSubscriptions()
    }

    func refreshBilling() { core.billing.refreshBilling() }

    func syncAppleLicense() { core.billing.syncAppleLicense() }

    func linkAppleLicense(_ value: String) { core.billing.linkAppleLicense(value: value) }

    func removeAppleLicense() { core.billing.removeAppleLicense() }

    func refreshAppleLicense() { core.billing.refreshAppleLicense() }
}
