package com.artemchep.keyguard.common.service.keepass.storage

import com.artemchep.keyguard.common.exception.GoogleDriveFileTrashedException
import com.artemchep.keyguard.common.exception.KeePassDatabaseModifiedExternallyException
import com.artemchep.keyguard.common.exception.KeePassFileAlreadyExistsException
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveKeyguardFiles
import com.artemchep.keyguard.common.service.keepass.StagedDatabase
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileVersion
import com.artemchep.keyguard.util.googledrive.GoogleDriveNewFile
import kotlinx.io.Source

/**
 * A KeePass database in Google Drive. Its change token is the entity tag
 * of the Drive API v2, the only version that makes an upload conditional:
 * a save fails instead of overwriting a change of another device.
 */
internal class KeePassDatabaseStorageGoogleDrive(
    private val location: GoogleDriveLocation.File,
    private val clientFactory: GoogleDriveClientFactory,
) : KeePassDatabaseStorage {
    override val decodeReadAttempts: Int = 2

    override fun isRetryableReadFailure(e: Exception): Boolean =
        e is GoogleDriveException && e.retryable

    private var client: GoogleDriveClient? = null

    override suspend fun exists(): Boolean = client().getFileVersion(location.fileId) != null

    override suspend fun stat(): KeePassDatabaseMetadata? = client()
        .getFileVersion(location.fileId)
        ?.requireNotTrashed()
        ?.toKeePassDatabaseMetadata()

    override suspend fun read(): Source {
        // Drive still serves a file from the trash; the user would not
        // expect it to keep syncing.
        client().getFileVersion(location.fileId)?.requireNotTrashed()
        return client().download(location.fileId)
    }

    override suspend fun publish(
        mode: KeePassDatabaseWriteMode,
        staged: StagedDatabase,
        expected: KeePassDatabaseMetadata?,
    ): KeePassDatabaseMetadata? = try {
        val etag = expected?.etag?.takeUnless { it.isBlank() }
        when {
            mode == KeePassDatabaseWriteMode.Create -> create(staged)
            etag != null -> client()
                .updateFileContentIfMatch(
                    fileId = location.fileId,
                    etag = etag,
                    contentLength = staged.size,
                    body = staged::replayTo,
                )
                .toKeePassDatabaseMetadata()

            else -> replace(staged)
        }
    } catch (e: GoogleDriveException) {
        throw e.toPublishException(mode)
    }

    /** Creates the file with its reserved ID, so that only one device creates it. */
    private suspend fun create(
        staged: StagedDatabase,
    ): KeePassDatabaseMetadata? {
        val file = GoogleDriveNewFile(
            id = location.fileId,
            name = location.fileName,
            parentId = location.parentId ?: GoogleDrive.ROOT_FOLDER_ID,
            mimeType = GoogleDriveKeyguardFiles.MIME_TYPE_KEEPASS,
            appProperties = mapOf(
                GoogleDriveKeyguardFiles.APP_PROPERTY to GoogleDriveKeyguardFiles.APP_PROPERTY_KEEPASS,
            ),
        )
        client().createFile(
            file = file,
            contentLength = staged.size,
            body = staged::replayTo,
        )
        // The next save needs the entity tag, which only v2 reports.
        return client().getFileVersion(location.fileId)?.toKeePassDatabaseMetadata()
    }

    /** Replaces the content without a condition, or creates the file if it is gone. */
    private suspend fun replace(
        staged: StagedDatabase,
    ): KeePassDatabaseMetadata? = try {
        client().updateFileContent(
            fileId = location.fileId,
            contentLength = staged.size,
            body = staged::replayTo,
        )
        client().getFileVersion(location.fileId)?.toKeePassDatabaseMetadata()
    } catch (_: GoogleDriveException.NotFound) {
        create(staged)
    }

    private fun GoogleDriveException.toPublishException(
        mode: KeePassDatabaseWriteMode,
    ): Exception = when {
        this is GoogleDriveException.PreconditionFailed -> KeePassDatabaseModifiedExternallyException(
            message = "KeePass database was modified externally while publishing.",
            cause = this,
        )

        this is GoogleDriveException.AlreadyExists && mode == KeePassDatabaseWriteMode.Create ->
            KeePassFileAlreadyExistsException(this)

        else -> this
    }

    private suspend fun client(): GoogleDriveClient {
        client?.let { return it }
        val created = clientFactory.create(location.account)
        client = created
        return created
    }
}

private fun GoogleDriveFileVersion.requireNotTrashed(): GoogleDriveFileVersion {
    if (trashed) {
        throw GoogleDriveFileTrashedException()
    }
    return this
}

private fun GoogleDriveFileVersion.toKeePassDatabaseMetadata(): KeePassDatabaseMetadata =
    KeePassDatabaseMetadata(
        etag = etag,
        lastModified = modifiedTime,
        size = size,
    )
