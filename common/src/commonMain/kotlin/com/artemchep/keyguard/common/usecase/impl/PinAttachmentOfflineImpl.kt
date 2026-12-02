package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.usecase.PinAttachmentOffline

class PinAttachmentOfflineImpl(
    private val offlineAttachmentService: OfflineAttachmentService,
) : PinAttachmentOffline {
    override fun invoke(
        tag: AttachmentOfflineEntity.Tag,
    ): IO<Unit> = offlineAttachmentService.pin(tag)
}
