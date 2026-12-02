package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.io.IO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * Keeps the offline copies in line with the vault: forgets the pins of
 * permanently deleted attachments, starts the fetches of missing or out of
 * date copies and deletes the files nothing refers to.
 */
interface OfflineAttachmentReconciler {
    /**
     * Reconciles once in the vault session. The app's worker
     * launches it when the vault is unlocked.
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
