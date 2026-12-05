package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.copy.DataDirectory
import com.artemchep.keyguard.copy.atomicDataDirectory
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent

class OfflineAttachmentDirProviderDesktop(
    private val dataDirectory: DataDirectory,
) : OfflineAttachmentDirProvider {
    override suspend fun root() = dataDirectory
        .atomicDataDirectory()
        .resolveDirectory(AtomicPathComponent.parse(OFFLINE_ATTACHMENTS_DIRECTORY_NAME))
}
