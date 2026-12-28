package com.artemchep.keyguard.copy

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.service.file.AtomicFileWriteOutcome
import com.artemchep.keyguard.common.service.file.DocumentAccess
import com.artemchep.keyguard.common.service.file.DocumentAccessException
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.service.file.FileMetadata
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.feature.filepicker.AndroidFileDropStorage
import java.io.FileNotFoundException
import kotlin.time.Instant
import kotlinx.io.IOException
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered

class FileServiceAndroid(
    private val context: Context,
    private val localFileService: FileServiceImpl = FileServiceImpl(),
) : FileService {
    private companion object {
        // ContentResolver.openOutputStream(uri) uses "w", and Android docs say
        // providers may or may not truncate for that mode.
        private const val WRITE_MODE_TRUNCATE = "wt"
    }

    override val documentAccess: DocumentAccess = AndroidDocumentAccess(context.contentResolver)

    override fun exists(uri: String): Boolean {
        val parsedUri = uri.toUri()
        return when (parsedUri.scheme) {
            "file" -> localFileService.exists(uri)

            else -> exists(parsedUri)
        }
    }

    private fun exists(uri: Uri): Boolean {
        val metadata = runCatching {
            queryOpenableMetadata(uri)
        }.getOrNull()
        metadata?.size?.let { size ->
            // When I create files using the document provider APIs it immediately
            // creates a 0-bytes file before returning a URI.
            return size > 0L
        }

        var stream: Source? = null
        return try {
            stream = readFromFile(uri.toString())
            true // exists
        } catch (_: Throwable) {
            false // doesn't exist
        } finally {
            try {
                stream?.close()
            } catch (_: IOException) {
                // Ignored
            }
        }
    }

    private fun queryOpenableMetadata(uri: Uri): FileMetadata? =
        context.contentResolver.query(
            uri,
            arrayOf(
                OpenableColumns.SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null

            val lastModified = cursor.getLongOrNull(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            FileMetadata(
                lastModified = lastModified
                    ?.takeIf { it > 0L }
                    ?.let(Instant::fromEpochMilliseconds),
                size = cursor.getLongOrNull(OpenableColumns.SIZE),
            )
        }

    private fun android.database.Cursor.getLongOrNull(
        columnName: String,
    ): Long? {
        val index = getColumnIndex(columnName)
        if (index < 0 || isNull(index)) {
            return null
        }

        return getLong(index)
    }

    override fun metadata(
        uri: String,
        accessToken: FileAccessToken?,
    ): FileMetadata? {
        val parsedUri = uri.toUri()
        return when (parsedUri.scheme) {
            "file" -> localFileService.metadata(
                uri = uri,
                accessToken = accessToken,
            )

            else -> runCatching {
                queryOpenableMetadata(parsedUri)
            }.getOrNull()
        }
    }

    override fun readFromFile(uri: String): Source {
        val parsedUri = uri.toUri()
        return when (parsedUri.scheme) {
            "file" -> localFileService.readFromFile(uri)

            else -> {
                openInputStreamOrThrow(parsedUri)
                    .asSource()
                    .buffered()
            }
        }
    }

    override fun writeToFile(uri: String): Sink {
        val parsedUri = uri.toUri()
        return when (parsedUri.scheme) {
            "file" -> localFileService.writeToFile(uri)

            else -> {
                openOutputStreamOrThrow(parsedUri, WRITE_MODE_TRUNCATE)
                    .asSink()
                    .buffered()
            }
        }
    }

    private fun openOutputStreamOrThrow(
        uri: Uri,
        mode: String,
    ) = openDocument(uri) { context.contentResolver.openOutputStream(uri, mode) }

    private fun openInputStreamOrThrow(
        uri: Uri,
    ) = openDocument(uri) { context.contentResolver.openInputStream(uri) }

    private inline fun <T : Any> openDocument(uri: Uri, open: () -> T?): T = try {
        open() ?: throw IOException("Content provider returned no stream.")
    } catch (e: SecurityException) {
        throw uri.openFailure(e)
    } catch (e: FileNotFoundException) {
        throw uri.openFailure(e)
    } catch (e: IllegalArgumentException) {
        throw uri.openFailure(e)
    }

    private fun Uri.openFailure(error: Exception): Exception = if (scheme == "content") {
        documentOpenFailure(toString(), authority, DocumentsContract.isTreeUri(this), error)
    } else {
        error
    }

    override fun atomicWriteToFile(
        uri: String,
        accessToken: FileAccessToken?,
        write: (Sink) -> Unit,
    ): AtomicFileWriteOutcome {
        val destination = uri.toUri()
        // SAF content:// documents cannot be renamed into place. Keep their
        // existing direct-write fallback and only use rename-over for file://.
        if (destination.scheme != "file") {
            return AtomicFileWriteOutcome.Unsupported
        }
        return localFileService.atomicWriteToFile(
            uri = uri,
            accessToken = accessToken,
            write = write,
        )
    }

    override fun delete(uri: String): Boolean {
        val parsedUri = uri.toUri()
        return when (parsedUri.scheme) {
            "file" -> localFileService.delete(uri)
            else -> {
                runCatchingNonFatal {
                    if (DocumentsContract.isDocumentUri(context, parsedUri)) {
                        DocumentsContract.deleteDocument(context.contentResolver, parsedUri)
                    } else {
                        context.contentResolver.delete(parsedUri, null, null) > 0
                    }
                }.getOrDefault(false)
            }
        }
    }

    override fun deleteManagedSourceFile(uri: String): Boolean =
        AndroidFileDropStorage.deleteIfManagedUri(
            context = context,
            uri = uri,
        )
}

// A cloud provider may report an offline document as not found. Only the local provider
// has a known path convention and reports missing tree children as invalid arguments.
internal fun documentOpenFailure(uri: String, authority: String?, tree: Boolean, error: Exception): Exception = when {
    error is SecurityException -> DocumentAccessException(uri, missing = false, cause = error)
    authority == "com.android.externalstorage.documents" &&
        (error is FileNotFoundException || (tree && error is IllegalArgumentException)) ->
        DocumentAccessException(uri, missing = true, cause = error)
    else -> error
}
