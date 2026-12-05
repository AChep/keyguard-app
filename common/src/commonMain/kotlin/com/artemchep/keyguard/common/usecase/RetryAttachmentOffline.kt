package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity

/**
 * Tries to make the offline copy of the attachment again after a failure.
 */
interface RetryAttachmentOffline : (AttachmentOfflineEntity.Tag) -> IO<Unit>
