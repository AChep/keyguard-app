package com.artemchep.keyguard.common.service.attachment.offline

import android.content.Context
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Keeps the copies in the app's files directory. The backup rules
 * already exclude all of it.
 */
class OfflineAttachmentDirProviderAndroid(
    private val context: Context,
) : OfflineAttachmentDirProvider {
    override suspend fun root() = withContext(Dispatchers.IO) {
        AtomicDirectoryDestination(
            root = context.filesDir.toLocalPath(),
            relativePath = AtomicRelativePath.fromComponents(
                AtomicPathComponent.parse(OFFLINE_ATTACHMENTS_DIRECTORY_NAME),
            ),
        )
    }
}
