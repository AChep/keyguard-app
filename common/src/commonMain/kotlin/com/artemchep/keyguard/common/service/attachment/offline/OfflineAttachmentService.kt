package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.io.IO
import kotlinx.coroutines.flow.Flow

/**
 * Keeps synced attachments available offline on this device.
 */
interface OfflineAttachmentService {
    /**
     * Pins the synced attachment by hand and starts making its copy. A pin
     * the setting made becomes one by hand. Does not wait for the copy.
     */
    fun pin(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit>

    /**
     * Pins the synced attachments for the setting that keeps every
     * attachment offline, with the account of the item of each. Only
     * inserts the pins: the caller starts the fetches. A pin that exists
     * stays as it is. Skips the attachments whose item is gone.
     */
    fun pinByRule(
        accountIdsByTag: Map<AttachmentOfflineEntity.Tag, String>,
    ): IO<Unit>

    /**
     * Stops making the copy, forgets the pin and deletes the copy.
     */
    fun unpin(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit>

    /**
     * Unpins the attachments as [unpin] does, but only the pins the
     * setting that keeps every attachment offline made. A pin made by
     * hand since stays. The pins go in one transaction. A copy that
     * fails to go does not keep the others: the call fails after the
     * rest are done, and the sweep deletes the file later.
     */
    fun unpinByRule(
        tags: Collection<AttachmentOfflineEntity.Tag>,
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
