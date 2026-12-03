package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.io.IO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * Keeps the offline copies in line with the vault: forgets the pins of
 * permanently deleted attachments, starts the fetches of missing or out of
 * date copies and deletes the files nothing refers to.
 *
 * Follows the setting that keeps every attachment offline. While it is on,
 * every synced attachment up to its maximum size gets a pin. Items in the
 * trash count. Items deleted on this device are skipped. The pins the
 * setting made of the other attachments go with their copies, and while
 * it is off all of them do. The pins of the setting get a fetch only while
 * the [OfflineAttachmentNetworkGate] allows it.
 */
interface OfflineAttachmentReconciler {
    /**
     * Reconciles every account, then again each time the setting that
     * keeps every attachment offline or its maximum size changes, and each
     * time the network gate opens. The app's worker launches it while the
     * vault is unlocked. A relaunch skips the values if the last run
     * applied them in full.
     */
    fun launch(
        scope: CoroutineScope,
    ): Job

    /**
     * Reconciles the copies of the account, or of every account if the
     * [accountId] is `null`. Only a reconcile of every account deletes the
     * directories of unknown accounts. Runs go one at a time.
     *
     * Starts the fetches it needs and does not wait for them. Never fails:
     * a failure is logged.
     *
     * @param resetAttempts makes the failed copies retryable again, as
     * after a sync.
     */
    fun reconcile(
        accountId: String? = null,
        resetAttempts: Boolean = false,
    ): IO<Unit>

    /**
     * Deletes the copies of the removed account. Its pins go with its
     * items. Never fails: a failure is logged.
     */
    fun purge(
        accountId: String,
    ): IO<Unit>
}
