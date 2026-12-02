package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.platform.AppleStorageDirectories
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.toNSURL
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSFilePosixPermissions
import platform.Foundation.NSURLIsExcludedFromBackupKey

// 0700
private const val PRIVATE_DIRECTORY_PERMISSIONS = 448

class OfflineAttachmentDirProviderApple(
    private val directories: AppleStorageDirectories,
) : OfflineAttachmentDirProvider {
    override suspend fun root(): AtomicDirectoryDestination = directories.data
        .resolveDirectory(AtomicPathComponent.parse(OFFLINE_ATTACHMENTS_DIRECTORY_NAME))

    /**
     * Creates the root and excludes it from iCloud and Time Machine
     * backups: a device fetches its copies again.
     */
    @OptIn(ExperimentalForeignApi::class)
    override suspend fun prepareForWrite() = withContext(Dispatchers.IO) {
        val path = root().path
        check(
            NSFileManager.defaultManager.createDirectoryAtPath(
                path.value,
                withIntermediateDirectories = true,
                attributes = mapOf(NSFilePosixPermissions to PRIVATE_DIRECTORY_PERMISSIONS),
                error = null,
            ),
        ) { "Could not create the offline attachments directory." }
        path.toNSURL().setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
        Unit
    }
}
