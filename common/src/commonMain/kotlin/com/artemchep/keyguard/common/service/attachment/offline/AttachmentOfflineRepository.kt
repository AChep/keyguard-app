package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import kotlinx.coroutines.flow.Flow

/**
 * The attachments this device keeps available offline, stored in the
 * vault database.
 */
interface AttachmentOfflineRepository {
    fun getAll(): IO<List<AttachmentOfflineEntity>>

    fun getAllFlow(): Flow<List<AttachmentOfflineEntity>>

    fun getByAccountId(
        accountId: String,
    ): IO<List<AttachmentOfflineEntity>>

    fun getByTag(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<AttachmentOfflineEntity?>

    /**
     * Inserts the [model] unless its attachment is already pinned, in which
     * case the row keeps its own pin id.
     */
    fun insertIfAbsent(
        model: AttachmentOfflineEntity,
    ): IO<Unit>

    /**
     * Points the attachment at a new [copy], with its key, and clears its
     * error. The update applies only while the row is still the pin
     * [pinId] the copy was made for.
     *
     * Returns the row as it was before the update, so the caller can delete
     * the replaced file, or `null` when nothing was updated and the new
     * file belongs to no one.
     */
    fun updateCopy(
        tag: AttachmentOfflineEntity.Tag,
        pinId: String,
        copy: AttachmentOfflineEntity.Copy,
    ): IO<AttachmentOfflineEntity?>

    /**
     * Sets or clears the error while the row is still the pin [pinId], so
     * a failed fetch of an old pin never marks the attachment pinned again
     * since.
     */
    fun updateError(
        tag: AttachmentOfflineEntity.Tag,
        pinId: String,
        error: DownloadInfoEntity.Error?,
    ): IO<Unit>

    /**
     * Forgets the copy and its key while the row still points at the
     * [fileId].
     */
    fun clearCopy(
        tag: AttachmentOfflineEntity.Tag,
        fileId: String,
    ): IO<Unit>

    /**
     * Removes the pin and returns the row as it was removed, so the caller
     * deletes the file the row pointed at even if a copy was committed
     * right before. Returns `null` if the attachment was not pinned.
     */
    fun removeByTag(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<AttachmentOfflineEntity?>
}
