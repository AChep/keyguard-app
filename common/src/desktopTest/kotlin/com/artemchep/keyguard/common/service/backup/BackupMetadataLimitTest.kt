package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.imports.BackupImportTestBase
import com.artemchep.keyguard.common.service.imports.IMPORT_TEST_NOW
import com.artemchep.keyguard.common.service.imports.ImportError
import com.artemchep.keyguard.common.service.imports.ImportOpenResult
import com.artemchep.keyguard.common.service.imports.ImportResult
import com.artemchep.keyguard.common.service.imports.importTestTemporaryDirProvider
import com.artemchep.keyguard.util.age.AgeSecret
import com.artemchep.keyguard.util.io.SourceTooLargeException
import com.artemchep.keyguard.util.zip.ZipEntry
import com.artemchep.keyguard.util.zip.createZipService
import kotlinx.coroutines.test.runTest
import kotlinx.io.discardingSink
import kotlinx.io.writeString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Cheap to exceed: only the test of the exact limit builds production-size text. */
private const val LIMIT = 64L * 1024L

class BackupMetadataLimitTest : BackupImportTestBase(maxMetadataBytes = LIMIT) {
    @Test
    fun `an oversized ZIP index stops backup before falling back to an older generation`() = runTest {
        backup(password = null)
        writeOversizedIndex(password = null)
        val writes = store.writtenKeys.toList()
        val deletions = store.deletedKeys.toList()

        assertFailsWith<SourceTooLargeException> { backup(password = null) }

        assertEquals(writes, store.writtenKeys)
        assertEquals(deletions, store.deletedKeys)
    }

    @Test
    fun `a readable sibling cannot hide an oversized age index during restore`() = runTest {
        val password = Password("backup password")
        backup(password)
        writeOversizedIndex(password, withSibling = true)

        val opened = serviceFor(store).open(LOCATION, password)
        assertEquals(ImportOpenResult.Failure(ImportError.TooLarge), opened)
    }

    @Test
    fun `opening oversized repository metadata reports the size error`() = runTest {
        val metadata = BackupRepositoryMetadata(repoId = "repo", createdAt = IMPORT_TEST_NOW)
        writePadded(BACKUP_REPO_FILE, BACKUP_REPO_ENTRY, Json.encodeToString(metadata))

        val opened = serviceFor(store).open(LOCATION, password = null)
        assertEquals(ImportOpenResult.Failure(ImportError.TooLarge), opened)
    }

    @Test
    fun `both manifest readers reject an oversized manifest before reading the vault`() = runTest {
        backup(password = null, includeAttachments = false)
        val result = serviceFor(store).open(LOCATION, password = null)
        val source = assertIs<ImportOpenResult.Success>(result).source
        try {
            val id = source.snapshots.single().id
            val manifest = assertNotNull(repository.readSnapshotManifest(store, null, id))
            writePadded("snapshots/$id.zip", "manifest.json", Json.encodeToString(manifest))

            assertFailsWith<SourceTooLargeException> { repository.readSnapshotManifest(store, null, id) }
            assertEquals(ImportResult.Failure(ImportError.TooLarge), source.parse(id, IMPORT_TEST_NOW))
        } finally {
            source.close()
        }
    }

    @Test
    fun `metadata at the exact production byte limit is readable`() = runTest {
        val repository = BackupRepositoryZipImpl(
            json = Json,
            zipService = createZipService(),
            temporaryDirProvider = importTestTemporaryDirProvider(),
        )
        val metadata = BackupRepositoryMetadata(repoId = "répo", createdAt = IMPORT_TEST_NOW)
        writePadded(
            path = BACKUP_REPO_FILE,
            name = BACKUP_REPO_ENTRY,
            json = Json.encodeToString(metadata),
            size = BACKUP_METADATA_MAX_BYTES,
        )

        assertEquals(metadata, repository.readMetadata(store, null))
    }

    @Test
    fun `an index exceeding the UTF-8 byte limit is never published`() = runTest {
        val metadata = BackupRepositoryMetadata(repoId = "repo", createdAt = IMPORT_TEST_NOW)
        val parent = "é".repeat((LIMIT / 2).toInt())
        val index = BackupIndex(indexId = "head", generation = 1L, parentIndexIds = setOf(parent))

        assertFailsWith<SourceTooLargeException> { repository.writeIndex(store, metadata, null, index) }
        assertTrue(store.writtenKeys.isEmpty())
    }

    @Test
    fun `a merged index over the limit stops backup before publishing a snapshot`() = runTest {
        backup(password = null, includeAttachments = false)
        val metadata = assertNotNull(repository.readMetadata(store, null))
        val head = repository.readIndexes(store, metadata, null).single()
        // Each sibling fits separately, but their UTF-8 paths alone fill the merged index's budget.
        val snapshot = head.snapshots.values.single().copy(path = "é".repeat((LIMIT / 4).toInt()))
        for (id in listOf("first", "second")) {
            val sibling = head.copy(
                generation = head.generation + 1,
                indexId = id,
                snapshots = mapOf(id to snapshot),
            )
            repository.writeIndex(store, metadata, null, sibling)
        }
        val writes = store.writtenKeys.toList()

        assertFailsWith<SourceTooLargeException> { backup(password = null, includeAttachments = false) }

        assertEquals(writes, store.writtenKeys)
        assertTrue(store.deletedKeys.isEmpty())
    }

    @Test
    fun `attachment streams can exceed the metadata limit`() = runTest {
        val path = "blobs/ab/cd/abcdef.zip"
        writePadded(path, "attachment.bin", "")

        val bytes = repository.readBlob(store, null, path) { it.transferTo(discardingSink()) }
        assertEquals(LIMIT + 1, bytes)
    }

    private suspend fun writeOversizedIndex(
        password: Password?,
        withSibling: Boolean = false,
    ) {
        val metadata = assertNotNull(repository.readMetadata(store, password))
        val head = repository.readIndexes(store, metadata, password).single()
        val next = head.copy(generation = head.generation + 1, indexId = "oversized")
        if (withSibling) {
            repository.writeIndex(store, metadata, password, next.copy(indexId = "valid"))
        }
        val generation = next.generation.toString().padStart(20, '0')
        val suffix = if (metadata.isAge) AGE_SUFFIX else ""
        writePadded(
            path = "indexes/$generation-${next.indexId}.zip$suffix",
            name = "index.json",
            json = Json.encodeToString(next),
            secret = metadata.indexIdentity,
        )
    }

    // Pad with whitespace so the JSON stays valid without building a large string.
    private suspend fun writePadded(
        path: String,
        name: String,
        json: String,
        secret: AgeSecret? = null,
        size: Long = LIMIT + 1,
    ) {
        val entry = ZipEntry(
            name = name,
            data = ZipEntry.Data.Out { sink ->
                sink.writeString(json)
                val padding = ByteArray(64 * 1024) { 0x20 }
                var remaining = size.toInt() - json.encodeToByteArray().size
                while (remaining > 0) {
                    val count = minOf(remaining, padding.size)
                    sink.write(padding, 0, count)
                    remaining -= count
                }
            },
        )
        store.writeBackupArchive(
            zipService = createZipService(),
            key = BackupObjectKey(path),
            mode = BackupWriteMode.CreateOrReplace,
            password = null,
            entries = listOf(entry),
            ageSecret = secret,
        )
    }
}
