package com.artemchep.keyguard.common.service.download.store

import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.common.util.fileNameStem
import com.artemchep.keyguard.copy.DataDirectory
import com.artemchep.keyguard.copy.atomicDownloadsDirectory
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicFileDestination
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent

private const val MAX_FILE_NAME_BYTES = 255

class DownloadFileStoreDesktop internal constructor(private val downloadsDirectory: () -> AtomicDirectoryDestination) :
    DownloadFileStoreLocalPath() {
    constructor(dataDirectory: DataDirectory) : this(dataDirectory::atomicDownloadsDirectory)

    override suspend fun destination(info: DownloadInfoEntity): AtomicFileDestination = downloadsDirectory()
        .resolve(info.storedFileName())

    // Keep the display name in the journal and the file in the directory swept
    // for interrupted writes. A bare name cannot identify which download owns it.
    private fun DownloadInfoEntity.storedFileName(): AtomicPathComponent {
        val downloadId = AtomicPathComponent.parse(id)
        val displayName = AtomicPathComponent.parse(name).value
        val stem = displayName.fileNameStem()
        val extension = displayName.substring(stem.length)
        val qualified = "$stem ($downloadId)$extension"
        val shortName = "$downloadId$extension"
        // A valid filename may already be at the filesystem's component limit.
        return when {
            qualified.encodeToByteArray().size <= MAX_FILE_NAME_BYTES -> AtomicPathComponent.parse(qualified)

            extension.length > 1 && shortName.encodeToByteArray().size <= MAX_FILE_NAME_BYTES ->
                AtomicPathComponent.parse(shortName)

            else -> downloadId
        }
    }
}
