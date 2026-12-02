package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity

/**
 * Keeps a copy of the synced attachment on this device, so it
 * opens without network.
 */
interface PinAttachmentOffline : (AttachmentOfflineEntity.Tag) -> IO<Unit>
