package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.common.usecase.GetAttachmentOfflineStatus
import kotlinx.coroutines.flow.Flow

class GetAttachmentOfflineStatusImpl(
    private val offlineAttachmentService: OfflineAttachmentService,
) : GetAttachmentOfflineStatus {
    override fun invoke(
        tag: AttachmentOfflineEntity.Tag,
    ): Flow<OfflineAttachmentStatus> = offlineAttachmentService.status(tag)
}
