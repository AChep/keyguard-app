package com.artemchep.keyguard.feature.attachments.model

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.usecase.GetAttachmentOfflineStatus
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflinePolicy
import com.artemchep.keyguard.common.usecase.PinAttachmentOffline
import com.artemchep.keyguard.common.usecase.RetryAttachmentOffline
import com.artemchep.keyguard.common.usecase.UnpinAttachmentOffline

/**
 * Keeps synced attachments available offline on this device.
 */
class AttachmentOffline(
    val getStatus: GetAttachmentOfflineStatus,
    val pin: PinAttachmentOffline,
    val unpin: UnpinAttachmentOffline,
    val retry: RetryAttachmentOffline,
    val getPolicy: GetAttachmentsOfflinePolicy,
)

/**
 * The offline copy of one synced attachment, and the
 * actions that change it.
 */
class AttachmentOfflineActions(
    val status: OfflineAttachmentStatus,
    val pin: IO<Unit>,
    val unpin: IO<Unit>,
    val retry: IO<Unit>,
    /**
     * The setting that keeps attachments offline covers this
     * attachment: it is on and the attachment is not larger
     * than its maximum size. The pin is not the user's to change.
     */
    val byAll: Boolean,
)
