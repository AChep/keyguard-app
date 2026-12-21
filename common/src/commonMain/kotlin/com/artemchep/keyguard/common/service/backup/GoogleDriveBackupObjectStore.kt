package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.exception.GoogleDriveBackupFolderMissingException
import com.artemchep.keyguard.common.service.deleteProbeQuietly
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.oldestFirst
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.util.googledrive.GoogleDriveByteRange
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveNewFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import com.artemchep.keyguard.util.io.spool.ByteSnapshot
import com.artemchep.keyguard.util.io.spool.copyTo
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered

/**
 * Stores backup objects in a Google Drive folder that Keyguard created.
 * [GoogleDriveBackupFiles] maps the keys to files.
 *
 * Drive allows files of the same name in a folder. Reads see the oldest
 * one, writes go to it, and a delete removes them all. A create that lost
 * a race with another device removes its own file again.
 */
class GoogleDriveBackupObjectStore internal constructor(
    private val client: GoogleDriveClient,
    folderId: String,
    private val stagingSpoolFactory: StagingSpoolFactory,
) : BackupObjectStore {
    override val capabilities: BackupObjectStoreCapabilities = BackupObjectStoreCapabilities(
        atomicWholeObjectWrite = true,
        atomicReplace = true,
        rangeRead = true,
        strongReadAfterWrite = true,
        // Drive's search may lag behind a write.
        strongListAfterWrite = false,
    )

    private val files = GoogleDriveBackupFiles(client, folderId)

    override suspend fun stat(
        key: BackupObjectKey,
    ): BackupObjectInfo? = translate(BackupObjectStoreOperation.Stat, key) {
        files.find(key)?.toBackupObjectInfo(key)
    }

    override suspend fun read(
        key: BackupObjectKey,
        range: BackupByteRange?,
    ): Source = translate(BackupObjectStoreOperation.Read, key, range) {
        val file = files.find(key)
            ?: throw BackupObjectStoreException.NotFound(key)
        client.download(
            fileId = file.id,
            range = range?.let { GoogleDriveByteRange(offset = it.offset, length = it.length) },
        ).translateReadSource(key, range)
    }

    override suspend fun write(
        key: BackupObjectKey,
        mode: BackupWriteMode,
        write: suspend (Sink) -> Unit,
    ): BackupObjectInfo = translate(BackupObjectStoreOperation.Write, key) {
        // An upload needs the length and a replayable body up front, so the
        // object is staged first.
        stagingSpoolFactory.stageBackupObject("Google Drive upload", write).use { snapshot ->
            val existing = files.find(key)
            val file = when {
                existing == null -> create(key, mode, snapshot)
                mode == BackupWriteMode.Create -> throw BackupObjectStoreException.AlreadyExists(key)
                else -> replace(existing.id, snapshot)
            }
            files.remember(key, file.id)
            file.toBackupObjectInfo(key)
        }
    }

    override suspend fun list(
        prefix: BackupObjectKeyPrefix,
        cursor: BackupListCursor?,
    ): BackupObjectListPage = translate(BackupObjectStoreOperation.List, key = null) {
        // Files of the same name are one object, and the oldest one is it.
        val items = files.listUnder(prefix)
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (key, candidates) ->
                candidates.oldestFirst().firstOrNull()?.toBackupObjectInfo(key)
            }
            .sortedBy { it.key.value }
        BackupObjectListPage(items = items)
    }

    override suspend fun delete(
        key: BackupObjectKey,
    ) {
        translate(BackupObjectStoreOperation.Delete, key) {
            val known = files.knownId(key)
            val ids = (findCopies(key, known).map { it.id } + listOfNotNull(known)).distinct()
            ids.forEach { id ->
                client.deleteFile(id)
            }
            files.forget(key)
        }
    }

    override suspend fun close() {
        translate(BackupObjectStoreOperation.Close, key = null) {
            client.close()
        }
    }

    private suspend fun create(
        key: BackupObjectKey,
        mode: BackupWriteMode,
        snapshot: ByteSnapshot,
    ): GoogleDriveFile {
        val (parentId, name) = files.placeOf(key)
        val created = client.createFile(
            file = GoogleDriveNewFile(
                name = name,
                parentId = parentId,
            ),
            contentLength = snapshot.size,
            body = { sink -> snapshot.copyTo(sink) },
        )
        // Another device may have created the key at the same time; the
        // oldest file is the one that everybody uses.
        val oldest = findCopies(key, created.id).firstOrNull()
        if (oldest == null || oldest.id == created.id) {
            return created
        }
        withContext(NonCancellable) {
            client.deleteFile(created.id)
        }
        return when (mode) {
            BackupWriteMode.Create -> throw BackupObjectStoreException.AlreadyExists(key)
            BackupWriteMode.CreateOrReplace -> replace(oldest.id, snapshot)
        }
    }

    private suspend fun findCopies(
        key: BackupObjectKey,
        knownId: String?,
    ): List<GoogleDriveFile> = try {
        files.findAll(key)
    } catch (error: GoogleDriveException) {
        // A broken listing can prevent both the probe write and its cleanup
        // from completing. Only the uploaded probe can be removed by ID alone.
        if (knownId != null && key.isTestProbe && error.isInvalidListing()) {
            deleteProbeQuietly { client.deleteFile(knownId) }
        }
        throw error
    }

    private suspend fun replace(
        fileId: String,
        snapshot: ByteSnapshot,
    ): GoogleDriveFile = client.updateFileContent(
        fileId = fileId,
        contentLength = snapshot.size,
        body = { sink -> snapshot.copyTo(sink) },
    )

    private inline fun <T> translate(
        operation: BackupObjectStoreOperation,
        key: BackupObjectKey?,
        range: BackupByteRange? = null,
        block: () -> T,
    ): T = try {
        block()
    } catch (e: GoogleDriveException) {
        throw e.toBackupObjectStoreException(operation, key, range)
    }

    private fun Source.translateReadSource(
        key: BackupObjectKey,
        range: BackupByteRange?,
    ): Source = object : TranslatingSource(this) {
        override fun <T> translate(
            block: () -> T,
        ): T = this@GoogleDriveBackupObjectStore.translate(
            operation = BackupObjectStoreOperation.Read,
            key = key,
            range = range,
            block = block,
        )
    }.buffered()
}

private fun GoogleDriveFile.toBackupObjectInfo(
    key: BackupObjectKey,
): BackupObjectInfo = BackupObjectInfo(
    key = key,
    size = size,
    updatedAt = modifiedTime,
)

// A malformed listing has no HTTP rejection status, unlike a denied request.
private fun GoogleDriveException.isInvalidListing(): Boolean =
    this is GoogleDriveException.Protocol && operation == GoogleDriveOperation.List && statusCode == null

// An error that does not fit the request, such as a 416 to a request
// without a range, falls through to the generic mapping.
private fun GoogleDriveException.toBackupObjectStoreException(
    operation: BackupObjectStoreOperation,
    key: BackupObjectKey?,
    range: BackupByteRange?,
): BackupObjectStoreException = when {
    this is GoogleDriveException.NotFound && key != null -> BackupObjectStoreException.NotFound(
        key = key,
        operation = operation,
        cause = this,
    )

    this is GoogleDriveException.AlreadyExists && key != null -> BackupObjectStoreException.AlreadyExists(
        key = key,
        cause = this,
    )

    this is GoogleDriveException.InvalidRange && key != null && range != null ->
        BackupObjectStoreException.InvalidRange(
            key = key,
            range = range,
            cause = this,
        )

    this is GoogleDriveException.AuthenticationFailed -> BackupObjectStoreException.AuthenticationFailed(
        operation = operation,
        cause = this,
    )

    this is GoogleDriveException.QuotaExceeded -> BackupObjectStoreException.InsufficientStorage(
        operation = operation,
        key = key,
        cause = this,
    )

    retryable -> BackupObjectStoreException.Transient(
        operation = operation,
        key = key,
        cause = this,
    )

    isInvalidListing() -> BackupObjectStoreException.InvalidListing(operation, key, cause = this)

    else -> BackupObjectStoreException.PermissionDenied(
        operation = operation,
        key = key,
        cause = this,
    )
}

class GoogleDriveBackupObjectStoreFactory internal constructor(
    private val clientFactory: GoogleDriveClientFactory,
    private val stagingSpoolFactory: StagingSpoolFactory,
) : BackupObjectStoreFactory {
    override suspend fun open(
        store: BackupStoreConfig,
    ): BackupObjectStore {
        val config = requireNotNull(store as? BackupStoreConfig.GoogleDrive) {
            "Backup Google Drive store configuration is required."
        }
        val account = requireNotNull(config.account) {
            "Backup Google Drive store is not configured."
        }
        val folderId = requireNotNull(config.folderId?.takeIf { it.isNotBlank() }) {
            "Backup Google Drive store is not configured."
        }
        val client = clientFactory.create(account)
        var opened = false
        try {
            // Checks the access up front, and that the folder is still there.
            val folder = client.getFile(folderId)
            if (folder == null || !folder.isFolder || folder.trashed) {
                throw GoogleDriveBackupFolderMissingException()
            }
            opened = true
        } catch (e: GoogleDriveException) {
            throw e.toBackupObjectStoreException(
                operation = BackupObjectStoreOperation.Open,
                key = null,
                range = null,
            )
        } finally {
            if (!opened) {
                withContext(NonCancellable) {
                    runCatching { client.close() }
                }
            }
        }
        return GoogleDriveBackupObjectStore(
            client = client,
            folderId = folderId,
            stagingSpoolFactory = stagingSpoolFactory,
        )
    }
}
