package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.exception.GoogleDriveBackupFolderMissingException
import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.test.MemoryStagingSpoolFactory
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveNewFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import com.artemchep.keyguard.util.io.readByteArrayAndClose
import kotlinx.coroutines.test.runTest
import kotlinx.io.Sink
import kotlinx.io.write
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleDriveBackupObjectStoreTest {
    private val drive = InMemoryGoogleDriveClient()
    private val stagingSpoolFactory = MemoryStagingSpoolFactory()
    private val account = OAuthAccount(
        providerAccountId = "p1",
        email = "user@example.com",
        grant = OAuthGrant.GooglePlayServices,
    )

    private suspend fun store(
        client: GoogleDriveClient = drive,
    ): BackupObjectStore {
        val folder = drive.files.firstOrNull { it.name == "Keyguard backups" }
            ?: drive.putFolder("Keyguard backups")
        return GoogleDriveBackupObjectStoreFactory(
            clientFactory = GoogleDriveClientFactory { client },
            stagingSpoolFactory = stagingSpoolFactory,
        ).open(
            BackupStoreConfig.GoogleDrive(
                account = account,
                folderId = folder.id,
                folderName = folder.name,
            ),
        )
    }

    private suspend fun BackupObjectStore.put(
        key: String,
        text: String,
        mode: BackupWriteMode = BackupWriteMode.CreateOrReplace,
    ) = write(BackupObjectKey(key), mode) { it.write(text.encodeToByteArray()) }

    private suspend fun BackupObjectStore.text(key: String) =
        read(BackupObjectKey(key)).readByteArrayAndClose().decodeToString()

    @Test
    fun `a nested key is a file named by the rest of the key in one subfolder`() = runTest {
        val store = store()

        val info = store.put("blobs/ab/cd/x.zip", "blob")

        assertEquals(4L, info.size)
        assertEquals("blob", store.text("blobs/ab/cd/x.zip"))
        assertEquals(4L, store.stat(BackupObjectKey("blobs/ab/cd/x.zip"))?.size)
        val subfolder = drive.files.single { it.isFolder && it.name == "blobs" }
        val file = drive.files.single { !it.isFolder && it.name == "ab/cd/x.zip" }
        assertEquals(listOf(subfolder.id), file.parents)
    }

    @Test
    fun `a create of an existing key fails while a replace keeps the file`() = runTest {
        val store = store()
        store.put("repo.zip", "one", BackupWriteMode.Create)
        val fileId = drive.files.single { it.name == "repo.zip" }.id

        assertFailsWith<BackupObjectStoreException.AlreadyExists> {
            store.put("repo.zip", "two", BackupWriteMode.Create)
        }
        store.put("repo.zip", "three")

        assertEquals("three", store.text("repo.zip"))
        assertEquals(listOf(fileId), drive.files.filter { it.name == "repo.zip" }.map { it.id })
    }

    @Test
    fun `a range read returns the slice`() = runTest {
        val store = store()
        store.put("repo.zip", "0123456789")

        val bytes = store.read(BackupObjectKey("repo.zip"), BackupByteRange(offset = 2, length = 3))
            .readByteArrayAndClose()

        assertContentEquals("234".encodeToByteArray(), bytes)
    }

    @Test
    fun `a missing key is absent`() = runTest {
        val store = store()

        assertNull(store.stat(BackupObjectKey("snapshots/s1.zip")))
        assertFailsWith<BackupObjectStoreException.NotFound> { store.text("repo.zip") }
    }

    @Test
    fun `a list sees the keys under the prefix in order`() = runTest {
        val store = store()
        store.put("snapshots/b.zip", "b")
        store.put("snapshots/a.zip", "a")
        store.put("indexes/1.zip", "i")
        store.put("repo.zip", "r")

        val snapshots = store.list(BackupObjectKeyPrefix("snapshots/")).items.map { it.key.value }
        val everything = store.list(BackupObjectKeyPrefix("")).items.map { it.key.value }

        assertEquals(listOf("snapshots/a.zip", "snapshots/b.zip"), snapshots)
        assertEquals(listOf("indexes/1.zip", "repo.zip", "snapshots/a.zip", "snapshots/b.zip"), everything)
    }

    @Test
    fun `a list follows every page`() = runTest {
        val store = store()
        val folder = drive.files.single { it.name == "Keyguard backups" }
        val indexes = drive.putFolder("indexes", parentId = folder.id)
        // The in-memory Drive lists 2 files a page, so these take 25 pages,
        // more than the 20 that a screen lists.
        val keys = (1..50).map { "indexes/${it.toString().padStart(2, '0')}.zip" }
        keys.forEach { key -> drive.putFile(key.substringAfter('/'), parentId = indexes.id) }

        val listed = store.list(BackupObjectKeyPrefix("indexes/")).items.map { it.key.value }

        assertEquals(keys, listed)
    }

    @Test
    fun `files of the same name are one object that is the oldest one and a delete removes them all`() = runTest {
        val store = store()
        val folder = drive.files.single { it.name == "Keyguard backups" }
        drive.putFile("repo.zip", parentId = folder.id, content = "old".encodeToByteArray())
        drive.putFile("repo.zip", parentId = folder.id, content = "newer".encodeToByteArray())

        assertEquals("old", store.text("repo.zip"))
        assertEquals(listOf("repo.zip"), store.list(BackupObjectKeyPrefix("")).items.map { it.key.value })
        store.delete(BackupObjectKey("repo.zip"))

        assertTrue(drive.files.none { it.name == "repo.zip" })
        assertNull(store.stat(BackupObjectKey("repo.zip")))
    }

    @Test
    fun `a create that lost a race removes its file`() = runTest {
        // Another device creates the key while this upload runs.
        val racing = racingClient()
        val store = store(racing)

        assertFailsWith<BackupObjectStoreException.AlreadyExists> {
            store.put("repo.zip", "mine", BackupWriteMode.Create)
        }

        val files = drive.files.filter { it.name == "repo.zip" }
        assertEquals(1, files.size)
        assertContentEquals("theirs".encodeToByteArray(), drive.content(files.single().id))
    }

    @Test
    fun `a replace that lost a race writes to the oldest file`() = runTest {
        val racing = racingClient()
        val store = store(racing)

        store.put("repo.zip", "mine")

        val files = drive.files.filter { it.name == "repo.zip" }
        assertEquals(1, files.size)
        assertContentEquals("mine".encodeToByteArray(), drive.content(files.single().id))
    }

    @Test
    fun `the health check passes`() = runTest {
        val result = store().test()

        assertTrue(result.deleted)
        assertEquals(true, result.rangeRead)
        assertTrue(drive.files.none { it.name.endsWith(".probe") })
    }

    @Test
    fun `a missing or trashed folder is a readable error`() = runTest {
        val factory = GoogleDriveBackupObjectStoreFactory(
            clientFactory = GoogleDriveClientFactory { drive },
            stagingSpoolFactory = stagingSpoolFactory,
        )
        val folder = drive.putFolder("Keyguard backups")
        drive.trash(folder.id)

        for (folderId in listOf(folder.id, "missing")) {
            assertFailsWith<GoogleDriveBackupFolderMissingException> {
                factory.open(BackupStoreConfig.GoogleDrive(account = account, folderId = folderId))
            }
        }
    }

    @Test
    fun `a full Drive is insufficient storage`() = runTest {
        val full = object : GoogleDriveClient by drive {
            override suspend fun createFile(
                file: GoogleDriveNewFile,
                contentLength: Long,
                body: suspend (Sink) -> Unit,
            ): GoogleDriveFile = throw GoogleDriveException.QuotaExceeded(
                operation = GoogleDriveOperation.CreateFile,
                fileId = null,
                statusCode = 403,
                reason = "storageQuotaExceeded",
            )
        }
        val store = store(full)

        val e = assertFailsWith<BackupObjectStoreException.InsufficientStorage> {
            store.put("repo.zip", "data")
        }
        assertEquals(BackupObjectKey("repo.zip"), e.key)
        assertFalse(e.retryable)
        assertIs<Readable>(e)
    }

    /** A client with which another device creates `repo.zip` first. */
    private fun racingClient(): GoogleDriveClient = object : GoogleDriveClient by drive {
        override suspend fun createFile(
            file: GoogleDriveNewFile,
            contentLength: Long,
            body: suspend (Sink) -> Unit,
        ): GoogleDriveFile {
            if (file.name == "repo.zip" && file.parentId != GoogleDrive.ROOT_FOLDER_ID) {
                drive.putFile("repo.zip", parentId = file.parentId, content = "theirs".encodeToByteArray())
            }
            return drive.createFile(file, contentLength, body)
        }
    }
}
