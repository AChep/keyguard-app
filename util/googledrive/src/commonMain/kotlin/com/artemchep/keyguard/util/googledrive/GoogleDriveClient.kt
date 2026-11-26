package com.artemchep.keyguard.util.googledrive

import kotlinx.io.Sink
import kotlinx.io.Source

/**
 * A client of the Google Drive API v3 for the files that the app created.
 *
 * Failures are reported as [GoogleDriveException]. A failure of the
 * [GoogleDriveAccessTokenProvider] is rethrown as is.
 */
interface GoogleDriveClient {
    suspend fun about(): GoogleDriveUser

    /** Returns the file, or null if it does not exist or the app can not see it. */
    suspend fun getFile(
        fileId: String,
    ): GoogleDriveFile?

    /** The caller owns the returned source and must close it. */
    suspend fun download(
        fileId: String,
        range: GoogleDriveByteRange? = null,
    ): Source

    suspend fun listFiles(
        query: GoogleDriveFileQuery,
        pageToken: String? = null,
        pageSize: Int? = null,
    ): GoogleDriveFilePage

    /** Reserves IDs for files that are created later. */
    suspend fun generateFileIds(
        count: Int,
    ): List<String>

    /**
     * Creates a folder. A [GoogleDriveException.Transient] failure may come
     * after the server created it, so the request is never retried.
     */
    suspend fun createFolder(
        name: String,
        parentId: String,
        appProperties: Map<String, String> = emptyMap(),
    ): GoogleDriveFile

    /**
     * Creates a file with [contentLength] bytes that [body] produces. A file
     * with the reserved [GoogleDriveNewFile.id] that exists already fails as
     * [GoogleDriveException.AlreadyExists].
     *
     * The [body] callback must produce the same bytes every time it is
     * called. A [GoogleDriveException.Transient] failure may come after the
     * server created the file, so the upload is never retried.
     */
    suspend fun createFile(
        file: GoogleDriveNewFile,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFile

    /** Uploads new content of an existing file, as a new revision. */
    suspend fun updateFileContent(
        fileId: String,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFile

    /** Deletes the file permanently; a missing file is not an error. */
    suspend fun deleteFile(
        fileId: String,
    )

    suspend fun close() {
        // Nothing to release by default.
    }
}
