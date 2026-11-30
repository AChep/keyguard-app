package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveByteRange
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveFilePage
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileQuery
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileVersion
import com.artemchep.keyguard.util.googledrive.GoogleDriveNewFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import com.artemchep.keyguard.util.googledrive.GoogleDriveUser
import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The Drive of one user, in memory. Like Drive, it allows files with the
 * same name in a folder, keeps trashed files out of listings, gives every
 * upload a new revision, gives every change a new entity tag, and lists in
 * pages of [pageSize].
 */
class InMemoryGoogleDriveClient(
    private val user: GoogleDriveUser = GoogleDriveUser(
        permissionId = "p1",
        emailAddress = "user@example.com",
        displayName = "User",
    ),
    private val pageSize: Int = 2,
) : GoogleDriveClient {
    private class Entry(
        var file: GoogleDriveFile,
        var content: ByteArray,
        var etag: String,
    )

    private val entries = LinkedHashMap<String, Entry>()
    private var lastId = 0
    private var lastRevision = 0
    private var lastEtag = 0
    private var now = Instant.parse("2026-11-28T10:00:00Z")

    /** The names of the calls, in order. */
    val calls = mutableListOf<String>()

    val files: List<GoogleDriveFile>
        get() = entries.values.map { it.file }

    fun content(fileId: String): ByteArray? = entries[fileId]?.content

    fun putFolder(
        name: String,
        parentId: String = GoogleDrive.ROOT_FOLDER_ID,
    ): GoogleDriveFile = put(
        id = newId(),
        name = name,
        parentId = parentId,
        mimeType = GoogleDrive.MIME_TYPE_FOLDER,
        appProperties = emptyMap(),
        content = ByteArray(0),
    )

    fun putFile(
        name: String,
        parentId: String,
        content: ByteArray = ByteArray(0),
        mimeType: String = "application/octet-stream",
        appProperties: Map<String, String> = emptyMap(),
    ): GoogleDriveFile = put(
        id = newId(),
        name = name,
        parentId = parentId,
        mimeType = mimeType,
        appProperties = appProperties,
        content = content,
    )

    fun trash(fileId: String) {
        val entry = checkNotNull(entries[fileId])
        entry.file = entry.file.copy(trashed = true)
        entry.etag = newEtag()
    }

    /** Changes the metadata of the file, as a rename in Drive does. */
    fun touch(fileId: String) {
        checkNotNull(entries[fileId]).etag = newEtag()
    }

    override suspend fun about(): GoogleDriveUser {
        calls += "about"
        return user
    }

    override suspend fun getFile(
        fileId: String,
    ): GoogleDriveFile? {
        calls += "getFile"
        return entries[fileId]?.file
    }

    override suspend fun getFileVersion(
        fileId: String,
    ): GoogleDriveFileVersion? {
        calls += "getFileVersion"
        return entries[fileId]?.version()
    }

    override suspend fun download(
        fileId: String,
        range: GoogleDriveByteRange?,
    ): Source {
        calls += "download"
        val content = entries[fileId]?.content
            ?: throw GoogleDriveException.NotFound(GoogleDriveOperation.Download, fileId)
        val from = (range?.offset ?: 0L).toInt().coerceAtMost(content.size)
        val to = range?.length
            ?.let { (from + it).toInt().coerceAtMost(content.size) }
            ?: content.size
        return Buffer().apply { write(content.copyOfRange(from, to)) }
    }

    override suspend fun listFiles(
        query: GoogleDriveFileQuery,
        pageToken: String?,
        pageSize: Int?,
    ): GoogleDriveFilePage {
        calls += "listFiles"
        val matches = entries.values
            .map { it.file }
            .filter { file -> !file.trashed && query.matches(file) }
        val from = pageToken?.toInt() ?: 0
        val to = (from + (pageSize ?: this.pageSize)).coerceAtMost(matches.size)
        return GoogleDriveFilePage(
            files = matches.subList(from, to),
            nextPageToken = to.takeIf { it < matches.size }?.toString(),
        )
    }

    override suspend fun generateFileIds(
        count: Int,
    ): List<String> {
        calls += "generateFileIds"
        return List(count) { newId() }
    }

    override suspend fun createFolder(
        name: String,
        parentId: String,
        appProperties: Map<String, String>,
    ): GoogleDriveFile {
        calls += "createFolder"
        return put(
            id = newId(),
            name = name,
            parentId = parentId,
            mimeType = GoogleDrive.MIME_TYPE_FOLDER,
            appProperties = appProperties,
            content = ByteArray(0),
        )
    }

    override suspend fun createFile(
        file: GoogleDriveNewFile,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFile {
        calls += "createFile"
        val id = file.id ?: newId()
        if (id in entries) {
            throw GoogleDriveException.AlreadyExists(GoogleDriveOperation.CreateFile, id)
        }
        return put(
            id = id,
            name = file.name,
            parentId = file.parentId,
            mimeType = file.mimeType ?: "application/octet-stream",
            appProperties = file.appProperties,
            content = read(contentLength, body),
        )
    }

    override suspend fun updateFileContent(
        fileId: String,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFile {
        calls += "updateFileContent"
        val entry = entries[fileId]
            ?: throw GoogleDriveException.NotFound(GoogleDriveOperation.UpdateFile, fileId)
        entry.replace(read(contentLength, body))
        return entry.file
    }

    override suspend fun updateFileContentIfMatch(
        fileId: String,
        etag: String,
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): GoogleDriveFileVersion {
        calls += "updateFileContentIfMatch"
        val entry = entries[fileId]
            ?: throw GoogleDriveException.NotFound(GoogleDriveOperation.UpdateFile, fileId)
        // Like Drive, the condition is checked when the content arrives.
        val content = read(contentLength, body)
        if (entry.etag != etag) {
            throw GoogleDriveException.PreconditionFailed(GoogleDriveOperation.UpdateFile, fileId)
        }
        entry.replace(content)
        return entry.version()
    }

    override suspend fun updateFileProperties(
        fileId: String,
        appProperties: Map<String, String>,
    ): GoogleDriveFile {
        calls += "updateFileProperties"
        val entry = entries[fileId]
            ?: throw GoogleDriveException.NotFound(GoogleDriveOperation.UpdateFile, fileId)
        entry.file = entry.file.copy(appProperties = entry.file.appProperties + appProperties)
        entry.etag = newEtag()
        return entry.file
    }

    override suspend fun deleteFile(
        fileId: String,
    ) {
        calls += "deleteFile"
        entries.remove(fileId)
    }

    private fun put(
        id: String,
        name: String,
        parentId: String,
        mimeType: String,
        appProperties: Map<String, String>,
        content: ByteArray,
    ): GoogleDriveFile {
        val time = tick()
        val file = GoogleDriveFile(
            id = id,
            name = name,
            mimeType = mimeType,
            size = content.size.toLong().takeUnless { mimeType == GoogleDrive.MIME_TYPE_FOLDER },
            createdTime = time,
            modifiedTime = time,
            headRevisionId = newRevision().takeUnless { mimeType == GoogleDrive.MIME_TYPE_FOLDER },
            md5Checksum = null,
            parents = listOf(parentId),
            trashed = false,
            appProperties = appProperties,
        )
        entries[id] = Entry(file, content, newEtag())
        return file
    }

    private fun Entry.replace(content: ByteArray) {
        this.content = content
        file = file.copy(
            size = content.size.toLong(),
            modifiedTime = tick(),
            headRevisionId = newRevision(),
        )
        etag = newEtag()
    }

    private fun Entry.version() = GoogleDriveFileVersion(
        id = file.id,
        etag = etag,
        headRevisionId = file.headRevisionId,
        size = file.size,
        modifiedTime = file.modifiedTime,
        trashed = file.trashed,
    )

    private suspend fun read(
        contentLength: Long,
        body: suspend (Sink) -> Unit,
    ): ByteArray {
        val buffer = Buffer()
        body(buffer)
        val bytes = buffer.readByteArray()
        check(bytes.size.toLong() == contentLength) {
            "The body has ${bytes.size} bytes, not $contentLength."
        }
        return bytes
    }

    private fun GoogleDriveFileQuery.matches(file: GoogleDriveFile): Boolean =
        (parentId == null || parentId in file.parents) &&
            (name == null || name == file.name) &&
            (mimeType == null || mimeType == file.mimeType) &&
            (excludeMimeType == null || excludeMimeType != file.mimeType) &&
            (appProperty == null || file.appProperties[appProperty!!.key] == appProperty!!.value)

    private fun newId(): String = "id${++lastId}"

    private fun newRevision(): String = "r${++lastRevision}"

    private fun newEtag(): String = "\"e${++lastEtag}\""

    private fun tick(): Instant {
        now += 1.seconds
        return now
    }
}
