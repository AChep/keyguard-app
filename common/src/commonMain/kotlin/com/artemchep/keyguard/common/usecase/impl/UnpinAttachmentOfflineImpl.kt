package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.usecase.UnpinAttachmentOffline

class UnpinAttachmentOfflineImpl(
    private val offlineAttachmentService: OfflineAttachmentService,
) : UnpinAttachmentOffline {
    override fun invoke(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit> = offlineAttachmentService.unpin(tag)
}
