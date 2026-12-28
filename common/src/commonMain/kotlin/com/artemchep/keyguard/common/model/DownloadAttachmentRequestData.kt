package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_BLOB_SCHEME as NATIVE_BLOB_URL_SCHEME

data class DownloadAttachmentRequestData(
    // ids
    val localCipherId: String,
    val remoteCipherId: String?,
    val attachmentId: String,
    // file info
    val source: Source,
    val name: String,
    val encryptionKey: ByteArray?,
) {
    sealed interface Source

    data class UrlSource(
        val url: String,
        val urlIsOneTime: Boolean,
    ) : Source

    data class DirectSource(
        val data: ByteArray,
    ) : Source {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (this::class != other?.let { it::class }) return false

            other as DirectSource

            if (!data.contentEquals(other.data)) return false

            return true
        }

        override fun hashCode(): Int {
            return data.contentHashCode()
        }
    }

    /**
     * A binary embedded in the current KeePass database. The hash reference is
     * stable; the session-bound loader resolves the database and validates
     * the current attachment before reading it.
     */
    data class KeePassSource(
        val hashRef: String,
        val expectedSize: Long?,
    ) : Source

    /**
     * The copy of the attachment that this device keeps available offline.
     * Requests reach the download journal, which opens while the vault is
     * locked, so the source carries neither the key nor the file: the
     * session-bound loader reads both from the vault at load time.
     */
    data object OfflineCopySource : Source

    /**
     * A blob of a native account on the device, by its id in hexadecimal:
     * the account is the item's. It carries no key: the file key is read from the item's row
     * under the vault's lock when it is opened.
     *
     * @property expectedSize the file's size, as the attachment lists it.
     */
    data class NativeSource(
        val blobId: String,
        val expectedSize: Long?,
    ) : Source {
        /** The attachment's `url`, which names the blob. */
        val url: String get() = NATIVE_BLOB_URL_SCHEME + blobId
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (this::class != other?.let { it::class }) return false

        other as DownloadAttachmentRequestData

        if (localCipherId != other.localCipherId) return false
        if (remoteCipherId != other.remoteCipherId) return false
        if (attachmentId != other.attachmentId) return false
        if (source != other.source) return false
        if (!encryptionKey.contentEquals(other.encryptionKey)) return false

        return true
    }

    override fun hashCode(): Int {
        var result = localCipherId.hashCode()
        result = 31 * result + (remoteCipherId?.hashCode() ?: 0)
        result = 31 * result + attachmentId.hashCode()
        result = 31 * result + source.hashCode()
        result = 31 * result + encryptionKey.contentHashCode()
        return result
    }
}
