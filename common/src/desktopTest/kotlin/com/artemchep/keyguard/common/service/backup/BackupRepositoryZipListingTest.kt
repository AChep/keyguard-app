package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.service.s3.InMemoryS3Client
import com.artemchep.keyguard.test.MemoryStagingSpoolFactory
import com.artemchep.keyguard.util.s3.S3Client
import com.artemchep.keyguard.util.s3.S3Exception
import com.artemchep.keyguard.util.s3.S3ListPage
import com.artemchep.keyguard.util.s3.S3Operation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BackupRepositoryZipListingTest : BackupRepositoryZipTestBase() {
    private val client = InMemoryS3Client(pageSize = 1)
    private val requested = mutableListOf<String?>()

    private val cycling = object : S3Client by client {
        override suspend fun listObjects(
            prefix: String,
            delimiter: String?,
            continuationToken: String?,
            maxKeys: Int?,
        ): S3ListPage {
            requested += continuationToken
            // End on a fourth request so a regression fails without hanging the test.
            return S3ListPage(
                objects = emptyList(),
                commonPrefixes = emptyList(),
                nextContinuationToken = listOf("first", "second", "first").getOrNull(requested.lastIndex),
            )
        }
    }

    private fun store(client: S3Client) = S3BackupObjectStore(
        client = client,
        prefix = "backups/",
        stagingSpoolFactory = MemoryStagingSpoolFactory(),
    )

    @Test
    fun `an S3 listing fails before following a repeated continuation token`() = runTest {
        val error = assertFailsWith<BackupObjectStoreException.InvalidListing> {
            repository.listSnapshotIds(store(cycling))
        }

        assertEquals(BackupObjectStoreOperation.List, error.operation)
        assertFalse(error.retryable)
        assertEquals(listOf(null, "first", "second"), requested)
    }

    @Test
    fun `the store test cleans up its probe after a listing cycle`() = runTest {
        assertFailsWith<BackupObjectStoreException.InvalidListing> { store(cycling).test() }

        assertEquals(listOf(null, "first", "second"), requested)
        assertTrue(client.objects.isEmpty())
    }

    @Test
    fun `a listing rejected by the S3 client reports the same failure`() = runTest {
        client.listError = S3Exception.Protocol(S3Operation.List, key = null, message = "repeated token")
        val error = assertFailsWith<BackupObjectStoreException.InvalidListing> {
            repository.listSnapshotIds(store(client))
        }

        assertSame(client.listError, error.cause)
    }

    @Test
    fun `an HTTP rejection keeps its permission error`() = runTest {
        client.listError = S3Exception.Protocol(S3Operation.List, key = null, message = "rejected", statusCode = 400)

        assertFailsWith<BackupObjectStoreException.PermissionDenied> {
            repository.listSnapshotIds(store(client))
        }
    }

    @Test
    fun `a long S3 listing follows every distinct continuation token`() = runTest {
        val ids = (1..50).map { it.toString().padStart(2, '0') }
        ids.forEach { id -> client.objects["backups/snapshots/$id.zip"] = byteArrayOf() }

        assertEquals(ids, repository.listSnapshotIds(store(client)))
    }
}
