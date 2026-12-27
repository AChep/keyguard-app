package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow

/**
 * Makes the offline copies of pinned attachments. The fetches run in the
 * vault session, so locking the vault cancels them.
 */
interface OfflineAttachmentFetcher {
    /**
     * The progress of the fetches that are running.
     */
    val progress: StateFlow<Map<AttachmentOfflineEntity.Tag, DownloadProgress.Loading>>

    /**
     * Check for missing files, clearing stale native bindings, and report whether work can
     * proceed now. Only automatic downloads depend on [ruleFetchesAllowed].
     */
    suspend fun needsFetch(
        pin: AttachmentOfflineEntity,
        attachment: BitwardenCipher.Attachment.Remote,
        ruleFetchesAllowed: Boolean,
    ): Boolean

    /**
     * Starts making a copy of the pinned attachment, unless one is being
     * made already. Does nothing if the copy is up to date. A fetch whose
     * attachment changed while it ran makes another copy.
     *
     * A pin of the setting that keeps every attachment offline downloads
     * only while the [OfflineAttachmentNetworkGate] allows it: its fetch
     * ends when the gate is closed, and stops a running download when the
     * gate closes. The stop is no failure. A pin by hand downloads on any
     * network.
     *
     * A failure is recorded on the pin, the returned job never fails.
     */
    fun launch(
        tag: AttachmentOfflineEntity.Tag,
    ): Job

    /**
     * Cancels the fetch of the attachment and waits for it to stop.
     */
    suspend fun cancel(
        tag: AttachmentOfflineEntity.Tag,
    )
}

/** Only a rule download watches network changes and counts against automatic intake. */
internal enum class AttachmentFetch {
    LocalOnly,
    Manual,
    Rule,
}
