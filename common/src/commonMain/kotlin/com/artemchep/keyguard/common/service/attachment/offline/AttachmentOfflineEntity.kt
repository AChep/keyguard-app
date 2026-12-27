package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.time.Instant

/**
 * An attachment this device keeps available offline. Pins are local
 * to the device and never sync.
 */
data class AttachmentOfflineEntity(
    val localCipherId: String,
    val attachmentId: String,
    val accountId: String,
    /**
     * The random id of the pin, not a secret. A copy is stored only
     * with the pin it was made for, not with one pinned again since.
     */
    val pinId: String,
    val createdAt: Instant,
    /**
     * Why the attachment is kept now, not how it was first pinned: a pin
     * by hand turns a pin of the setting into one by hand. The setting
     * that keeps every attachment offline removes only its own pins, when
     * turned off or when the attachment is above its maximum size.
     */
    val keptBy: AttachmentOfflineKeptBy = AttachmentOfflineKeptBy.PINNED,
    /**
     * The copy on disk, `null` until the first one lands.
     */
    val offlineCopy: Copy? = null,
    /**
     * The last failure to make a copy.
     */
    val error: DownloadInfoEntity.Error? = null,
    /** Verified native content retained by this pin, independent of the device download rule. */
    val nativeBlobId: Id? = null,
) {
    val tag: Tag
        get() = Tag(
            localCipherId = localCipherId,
            attachmentId = attachmentId,
        )

    data class Tag(
        val localCipherId: String,
        val attachmentId: String,
    )

    data class Copy(
        val fileId: String,
        /**
         * The random key that encrypts this copy on disk, and no other.
         * It never leaves the vault database.
         */
        val keyBase64: String,
        /**
         * What the copy was made from. It no longer matches
         * once the attachment changes.
         */
        val fingerprint: String,
        val plainSize: Long,
        val cachedAt: Instant,
    ) {
        // A copy that ends up in a log or an error message must not take its key along.
        override fun toString(): String =
            "Copy(fileId=$fileId, keyBase64=<redacted>, fingerprint=$fingerprint, " +
                "plainSize=$plainSize, cachedAt=$cachedAt)"
    }
}
