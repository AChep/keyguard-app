package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.service.googledrive.listAllFiles
import com.artemchep.keyguard.common.service.googledrive.oldestFirst
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileQuery
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Maps backup keys to the files in a Google Drive folder. A key without a
 * slash is a file in the folder. A key `segment/rest` is a file named
 * `rest` in the subfolder `segment`: Drive allows a slash in a name, so
 * `blobs/ab/cd/x.zip` needs a single subfolder.
 *
 * It remembers the files that it found or that were written, so that a
 * read right after a write does not depend on Drive's search.
 */
internal class GoogleDriveBackupFiles(
    private val client: GoogleDriveClient,
    private val folderId: String,
) {
    private class Known(
        /** Null for a key that this store deleted. */
        val fileId: String?,
    )

    private val mutex = Mutex()

    private val known = HashMap<BackupObjectKey, Known>()

    private val subfolders = GoogleDriveBackupSubfolders(client, folderId)

    /** The file of the key, or null if there is none. */
    suspend fun find(
        key: BackupObjectKey,
    ): GoogleDriveFile? {
        val entry = mutex.withLock { known[key] }
        val fileId = entry?.fileId
        return when {
            entry == null -> search(key)
            fileId == null -> null
            // A lookup by ID does not depend on Drive's search.
            else -> client.getFile(fileId)?.takeIf { it.isObject }
                ?: search(key)
        }
    }

    /** The files of the key, oldest first. */
    suspend fun findAll(
        key: BackupObjectKey,
    ): List<GoogleDriveFile> {
        val (segment, name) = key.toDrivePath()
        val parentId = if (segment != null) {
            subfolders.find(segment) ?: return emptyList()
        } else {
            folderId
        }
        return client
            .listUncapped(GoogleDriveFileQuery(parentId = parentId, name = name))
            .filter { it.isObject }
            .oldestFirst()
    }

    /** The folder for the file of the key, created if needed, and its name. */
    suspend fun placeOf(
        key: BackupObjectKey,
    ): Pair<String, String> {
        val (segment, name) = key.toDrivePath()
        val parentId = segment?.let { subfolders.getOrCreate(it) } ?: folderId
        return parentId to name
    }

    /** The files whose keys start with the [prefix], with their keys. */
    suspend fun listUnder(
        prefix: BackupObjectKeyPrefix,
    ): List<Pair<BackupObjectKey, GoogleDriveFile>> {
        val value = prefix.value
        if ('/' !in value) {
            return listAtTop(value)
        }
        val segment = value.substringBefore('/')
        return subfolders.find(segment)
            ?.let { subfolderId -> filesIn(subfolderId, segment, value.substringAfter('/')) }
            .orEmpty()
    }

    suspend fun knownId(
        key: BackupObjectKey,
    ): String? = mutex.withLock { known[key]?.fileId }

    suspend fun remember(
        key: BackupObjectKey,
        fileId: String,
    ) {
        mutex.withLock { known[key] = Known(fileId) }
    }

    /** Remembers that the key was deleted. */
    suspend fun forget(
        key: BackupObjectKey,
    ) {
        mutex.withLock { known[key] = Known(fileId = null) }
    }

    private suspend fun search(
        key: BackupObjectKey,
    ): GoogleDriveFile? {
        val file = findAll(key).firstOrNull()
        mutex.withLock {
            if (file != null) known[key] = Known(file.id) else known.remove(key)
        }
        return file
    }

    /** The files and subfolders at the top whose names start with [namePrefix]. */
    private suspend fun listAtTop(
        namePrefix: String,
    ): List<Pair<BackupObjectKey, GoogleDriveFile>> {
        val folders = client
            .listUncapped(GoogleDriveFileQuery(parentId = folderId, mimeType = GoogleDrive.MIME_TYPE_FOLDER))
            .filter { it.name.startsWith(namePrefix) }
            .oldestFirst()
            .distinctBy { it.name }
        return filesIn(folderId, segment = null, namePrefix = namePrefix) +
            folders.flatMap { folder -> filesIn(folder.id, folder.name, namePrefix = "") }
    }

    /** The files in the folder whose names start with [namePrefix], with their keys. */
    private suspend fun filesIn(
        parentId: String,
        segment: String?,
        namePrefix: String,
    ): List<Pair<BackupObjectKey, GoogleDriveFile>> = client
        .listUncapped(GoogleDriveFileQuery(parentId = parentId, excludeMimeType = GoogleDrive.MIME_TYPE_FOLDER))
        .filter { it.name.startsWith(namePrefix) }
        .mapNotNull { file ->
            val value = if (segment != null) "$segment/${file.name}" else file.name
            // A name that another app gave a file may not be a valid key.
            val key = runCatching { BackupObjectKey(value) }.getOrNull()
                ?: return@mapNotNull null
            key to file
        }
}

/**
 * The subfolders of the keys `segment/rest`. Two devices may create a
 * subfolder at the same time; the oldest one is the one that everybody uses.
 */
private class GoogleDriveBackupSubfolders(
    private val client: GoogleDriveClient,
    private val folderId: String,
) {
    private val mutex = Mutex()

    private val ids = HashMap<String, String>()

    suspend fun find(
        segment: String,
    ): String? = mutex.withLock { ids[segment] }
        ?: named(segment)
            .firstOrNull()
            ?.id
            ?.also { id -> mutex.withLock { ids[segment] = id } }

    suspend fun getOrCreate(
        segment: String,
    ): String {
        find(segment)?.let { return it }
        val created = client.createFolder(
            name = segment,
            parentId = folderId,
        )
        // Another device may have created it at the same time, so this one
        // goes again.
        val oldest = named(segment).firstOrNull()
        val id = if (oldest != null && oldest.id != created.id) {
            withContext(NonCancellable) {
                runCatching { client.deleteFile(created.id) }
            }
            oldest.id
        } else {
            created.id
        }
        mutex.withLock { ids[segment] = id }
        return id
    }

    private suspend fun named(
        segment: String,
    ): List<GoogleDriveFile> = client
        .listUncapped(
            GoogleDriveFileQuery(
                parentId = folderId,
                name = segment,
                mimeType = GoogleDrive.MIME_TYPE_FOLDER,
            ),
        )
        .oldestFirst()
}

/**
 * Lists every page of the [query]. Backup index files are never deleted, so
 * a capped listing would sooner or later hide the newest backups.
 */
private suspend fun GoogleDriveClient.listUncapped(
    query: GoogleDriveFileQuery,
): List<GoogleDriveFile> = listAllFiles(query, maxPages = null)

/** The subfolder of a key, if any, and the name of its file. */
private fun BackupObjectKey.toDrivePath(): Pair<String?, String> {
    val slash = value.indexOf('/')
    return if (slash < 0) {
        null to value
    } else {
        value.substring(0, slash) to value.substring(slash + 1)
    }
}

/** A file that holds an object: not a folder, and not in the trash. */
private val GoogleDriveFile.isObject: Boolean
    get() = !isFolder && !trashed
