package com.artemchep.keyguard.apple.billing

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable

/**
 * Subscriptions, in-app purchases and the Apple license. Reached through [KeyguardCore.billing].
 */
class KeyguardBillingCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val subscriptionsController get() = controllers.subscriptionsController

    // Subscriptions / in-app purchases

    fun observeSubscriptions(
        onChange: (SubscriptionsSnapshot) -> Unit,
    ): KeyguardCancellable = subscriptionsController.observeSubscriptions(onChange)

    fun purchaseSubscription(id: String) = subscriptionsController.purchase(id)

    fun restorePurchases() = subscriptionsController.restorePurchases()

    fun manageSubscriptions() = subscriptionsController.manageSubscriptions()

    fun startBilling() = subscriptionsController.start()

    fun refreshBilling() = subscriptionsController.refresh()

    fun syncAppleLicense() = subscriptionsController.syncLicense()

    fun linkAppleLicense(value: String) = subscriptionsController.linkLicense(value)

    fun removeAppleLicense() = subscriptionsController.removeLicense()

    fun refreshAppleLicense() = subscriptionsController.refreshLicense()
}
