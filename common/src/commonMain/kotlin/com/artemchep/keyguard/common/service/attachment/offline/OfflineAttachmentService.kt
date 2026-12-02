package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.io.IO
import kotlinx.coroutines.flow.Flow

/**
 * Keeps synced attachments available offline on this device.
 */
interface OfflineAttachmentService {
    /**
     * Pins the synced attachment and starts making its copy. Does
     * not wait for the copy.
     */
    fun pin(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit>

    /**
     * Stops making the copy, forgets the pin and deletes the copy.
     */
    fun unpin(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit>

    /**
     * Forgets the last failure and starts making the copy again.
     */
    fun retry(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit>

    fun status(
        tag: AttachmentOfflineEntity.Tag,
    ): Flow<OfflineAttachmentStatus>
}
