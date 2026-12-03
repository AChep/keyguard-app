package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.keepass.isKeePassAttachmentUrl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository

/**
 * What an offline copy of the [attachment] is made from. A copy whose
 * fingerprint differs from the one of the current attachment is out of date.
 */
fun offlineAttachmentFingerprint(
    attachment: BitwardenCipher.Attachment.Remote,
): String {
    val url = attachment.url
    return if (url != null && url.isKeePassAttachmentUrl()) {
        // The hash reference names the content of a KeePass binary.
        "kp:$url:${attachment.size}"
    } else {
        // Bitwarden never changes the content behind an attachment id. The
        // stored download URL changes, so it is not a part of the fingerprint.
        "bw:${attachment.id}:${attachment.size}"
    }
}

/**
 * Whether the [pin] has a copy of the current [attachment] on disk.
 */
suspend fun OfflineAttachmentFileStore.hasCurrentCopy(
    pin: AttachmentOfflineEntity,
    attachment: BitwardenCipher.Attachment.Remote,
): Boolean {
    val copy = pin.offlineCopy
        ?: return false
    return copy.fingerprint == offlineAttachmentFingerprint(attachment) &&
        exists(pin.accountId, copy.fileId)
}

/**
 * The copy a pin has on disk, with the attachment it belongs to.
 */
class PinnedOfflineCopy(
    val pin: AttachmentOfflineEntity,
    val copy: AttachmentOfflineEntity.Copy,
    val cipher: BitwardenCipher,
    val attachment: BitwardenCipher.Attachment.Remote,
    /**
     * Whether the copy is of the attachment as it is now
     * and its file exists.
     */
    val isCurrent: Boolean,
)

/**
 * Returns the copy of the pinned attachment, or `null` if the attachment
 * is not pinned, has no copy yet or is gone.
 */
suspend fun findPinnedOfflineCopy(
    tag: AttachmentOfflineEntity.Tag,
    repository: AttachmentOfflineRepository,
    cipherRepository: BitwardenCipherRepository,
    fileStore: OfflineAttachmentFileStore,
): PinnedOfflineCopy? {
    val pin = repository.getByTag(tag).bind()
        ?: return null
    val copy = pin.offlineCopy
    // An attachment that is gone has no copy to read,
    // the reconciler removes its pin.
    val cipher = copy?.let { cipherRepository.getById(tag.localCipherId).bind() }
    val attachment = cipher?.findOfflineAttachment(tag.attachmentId)
    return if (copy != null && cipher != null && attachment != null) {
        PinnedOfflineCopy(
            pin = pin,
            copy = copy,
            cipher = cipher,
            attachment = attachment,
            isCurrent = fileStore.hasCurrentCopy(pin, attachment),
        )
    } else {
        null
    }
}

/**
 * The attachments that can be available offline: the synced ones, not
 * the ones that wait for an upload.
 */
fun BitwardenCipher.offlineAttachments(): Sequence<BitwardenCipher.Attachment.Remote> = attachments
    .asSequence()
    .filterIsInstance<BitwardenCipher.Attachment.Remote>()

/**
 * Returns the attachment that can be available offline, see
 * [offlineAttachments].
 */
fun BitwardenCipher.findOfflineAttachment(
    attachmentId: String,
): BitwardenCipher.Attachment.Remote? = offlineAttachments()
    .firstOrNull { it.id == attachmentId }
