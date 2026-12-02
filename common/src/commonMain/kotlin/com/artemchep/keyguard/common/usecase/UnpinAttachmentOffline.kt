package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity

/**
 * Deletes the offline copy of the attachment from this device.
 */
interface UnpinAttachmentOffline : (AttachmentOfflineEntity.Tag) -> IO<Unit>
