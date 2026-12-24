package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.common.service.googledrive.listAllFiles
import com.artemchep.keyguard.test.MemoryStagingSpoolFactory
import com.artemchep.keyguard.util.googledrive.GoogleDriveClient
import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveFilePage
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileQuery
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import kotlinx.coroutines.test.runTest
import kotlinx.io.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class GoogleDriveBackupListingTest {
    private val drive = InMemoryGoogleDriveClient()
    private val requested = mutableListOf<String?>()

    private fun cyclingClient(cycle: (GoogleDriveFileQuery) -> Boolean = { true }) =
        object : GoogleDriveClient by drive {
            override suspend fun listFiles(
                query: GoogleDriveFileQuery,
                pageToken: String?,
                pageSize: Int?,
            ): GoogleDriveFilePage {
                if (!cycle(query)) return drive.listFiles(query, pageToken, pageSize)
                if (pageToken == null) requested.clear()
                requested += pageToken
                // Stop on a fourth request so a regression cannot hang the test.
                return GoogleDriveFilePage(
                    files = emptyList(),
                    nextPageToken = listOf("first", "second", "first").getOrNull(requested.lastIndex),
                )
            }
        }

    private fun store(client: GoogleDriveClient) = GoogleDriveBackupObjectStore(
        client = client,
        folderId = drive.putFolder("Keyguard backups").id,
        stagingSpoolFactory = MemoryStagingSpoolFactory(),
    )

    @Test
    fun `a list fails before following a repeated Drive page token`() = runTest {
        val error = assertFailsWith<BackupObjectStoreException.InvalidListing> {
            store(cyclingClient()).list(BackupObjectKeyPrefix("indexes/"))
        }
        assertEquals(BackupObjectStoreOperation.List, error.operation)
        assertFalse(error.retryable)
        assertIs<GoogleDriveException.Protocol>(error.cause)
        assertEquals(listOf(null, "first", "second"), requested)
    }

    @Test
    fun `a rejected Drive listing keeps its permission error`() = runTest {
        val client = cyclingClient {
            throw GoogleDriveException.Protocol(GoogleDriveOperation.List, null, "rejected", statusCode = 400)
        }

        assertFailsWith<BackupObjectStoreException.PermissionDenied> {
            store(client).list(BackupObjectKeyPrefix("indexes/"))
        }
    }

    @Test
    fun `a screen listing still stops after twenty pages by default`() = runTest {
        repeat(41) { drive.putFolder("folder-$it") }

        assertEquals(40, drive.listAllFiles(GoogleDriveFileQuery()).size)
    }

    @Test
    fun `a capped list checks only the tokens it would follow`() = runTest {
        val client = cyclingClient()
        val query = GoogleDriveFileQuery()

        client.listAllFiles(query, maxPages = 3)
        assertEquals(listOf(null, "first", "second"), requested)
        assertFailsWith<GoogleDriveException.Protocol> {
            client.listAllFiles(query, maxPages = 4)
        }
        assertEquals(listOf(null, "first", "second"), requested)
    }

    @Test
    fun `a cycle during the duplicate check removes only the uploaded probe`() = runTest {
        var otherId: String? = null
        val client = cyclingClient { query ->
            if ("createFile" !in drive.calls) return@cyclingClient false
            if (otherId == null) {
                otherId = drive.putFile(
                    name = checkNotNull(query.name),
                    parentId = checkNotNull(query.parentId),
                ).id
            }
            true
        }

        val error = assertFailsWith<BackupObjectStoreException.InvalidListing> { store(client).test() }

        assertEquals(BackupObjectStoreOperation.Write, error.operation)
        assertEquals(listOf(null, "first", "second"), requested)
        val other = drive.files.single { it.name.endsWith(".probe") }
        assertEquals(otherId, other.id)
    }

    @Test
    fun `a failed duplicate check leaves a normal backup untouched`() = runTest {
        val client = cyclingClient { "createFile" in drive.calls }

        assertFailsWith<BackupObjectStoreException.InvalidListing> {
            store(client).write(BackupObjectKey("repo.zip"), BackupWriteMode.Create) {
                it.write(byteArrayOf(1))
            }
        }

        assertTrue(drive.files.any { it.name == "repo.zip" })
    }

    @Test
    fun `a cycle that persists during cleanup still removes the uploaded probe`() = runTest {
        var listing = false
        val client = cyclingClient { query ->
            if (query.excludeMimeType != null) listing = true
            listing
        }

        val error = assertFailsWith<BackupObjectStoreException.InvalidListing> { store(client).test() }

        assertEquals(BackupObjectStoreOperation.List, error.operation)
        assertTrue(drive.files.none { it.name.endsWith(".probe") })
    }
}
