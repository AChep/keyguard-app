package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent

/**
 * The persistent storage of offline attachment copies. It is not a cache
 * directory, so the system never evicts it.
 */
interface OfflineAttachmentDirProvider {
    /**
     * The `offline_attachments` directory, with a directory per account.
     * Resolving it creates nothing.
     */
    suspend fun root(): AtomicDirectoryDestination

    /**
     * The `offline_attachments/<accountId>` directory. Resolving it
     * creates nothing.
     */
    suspend fun get(
        accountId: String,
    ): AtomicDirectoryDestination = root()
        .resolveDirectory(AtomicPathComponent.parse(accountId))

    /**
     * Readies the [root] before a copy is written into it. A platform
     * that backs up the app's data excludes the root here.
     */
    suspend fun prepareForWrite() = Unit
}

internal const val OFFLINE_ATTACHMENTS_DIRECTORY_NAME = "offline_attachments"
