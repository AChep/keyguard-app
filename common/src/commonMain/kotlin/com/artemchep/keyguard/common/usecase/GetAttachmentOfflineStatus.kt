package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import kotlinx.coroutines.flow.Flow

interface GetAttachmentOfflineStatus : (AttachmentOfflineEntity.Tag) -> Flow<OfflineAttachmentStatus>
