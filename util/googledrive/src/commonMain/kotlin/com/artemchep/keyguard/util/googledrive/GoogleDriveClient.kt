package com.artemchep.keyguard.util.googledrive

import kotlinx.io.Sink
import kotlinx.io.Source

/**
 * A client of the Google Drive API v3 for the files that the app created,
 * and of v2 for the conditional upload that v3 lacks.
 *
 * Failures are reported as [GoogleDriveException]. A failure of the
 * [GoogleDriveAccessTokenProvider] is rethrown as is.
 */
@Suppress("TooManyFunctions")
interface GoogleDriveClient {
    suspend fun about(): GoogleDriveUser

    /** Returns the file, or null if it does not exist or the app can not see it. */
    suspend fun getFile(
        fileId: String,
    ): GoogleDriveFile?

    /**
     * Returns the version of the file, for [updateFileContentIfMatch], or
     * null if it does not exist or the app can not see it.
     */
    suspend fun getFileVersion(
        fileId: String,
    ): GoogleDriveFileVersion?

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

    /**
     * Uploads new content of an existing file, as a new revision, if the
     * file still has the [etag] of a [GoogleDriveFileVersion]. Fails with
     * [GoogleDriveException.PreconditionFailed] when the file changed, also
     * while the upload was in progress. Only the Drive API v2 honours the
     * condition, so this request goes to v2.
     */
    suspend fun updateFileContentIfMatch(
        fileId: String,
        etag: String,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFileVersion

    /**
     * Sets the [appProperties] of a file, keeping its other app properties.
     * Fails with [GoogleDriveException.NotFound] when this app has no access
     * to the file.
     */
    suspend fun updateFileProperties(
        fileId: String,
        appProperties: Map<String, String>,
    ): GoogleDriveFile

    /** Deletes the file permanently; a missing file is not an error. */
    suspend fun deleteFile(
        fileId: String,
    )

    suspend fun close() {
        // Nothing to release by default.
    }
}
