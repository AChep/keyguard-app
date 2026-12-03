package com.artemchep.keyguard.common.service.attachment.offline

/**
 * Whether this device keeps a copy of an attachment available offline.
 */
sealed interface OfflineAttachmentStatus {
    /** Not pinned. */
    data object None : OfflineAttachmentStatus

    /**
     * Pinned, and the copy is being made or waits for its turn. The
     * progress is unknown until the download starts.
     */
    data class Saving(
        val downloaded: Long? = null,
        val total: Long? = null,
    ) : OfflineAttachmentStatus

    /**
     * Pinned by the setting that keeps every attachment offline, and the
     * copy waits for a network the setting allows.
     */
    data object WaitingForNetwork : OfflineAttachmentStatus

    data object Available : OfflineAttachmentStatus

    /**
     * The last attempt to make the copy failed. Keyguard tries again by
     * itself a few times, the user can always try again.
     */
    data object Failed : OfflineAttachmentStatus
}
