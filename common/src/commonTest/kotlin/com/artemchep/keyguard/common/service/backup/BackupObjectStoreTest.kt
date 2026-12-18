package com.artemchep.keyguard.common.service.backup

import com.artemchep.keyguard.util.io.atomic.AchievedSyncLevel
import com.artemchep.keyguard.util.io.atomic.AtomicCleanupIncompleteException
import com.artemchep.keyguard.util.io.atomic.AtomicWriteReceipt
import com.artemchep.keyguard.util.io.atomic.SyncLevel
import com.artemchep.keyguard.util.io.atomic.SynchronizationPolicy
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlinx.io.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BackupObjectStoreTest {
    @Test
    fun `cancelling verification still deletes the published probe`() = runTest {
        val store = ProbeFakeBackupObjectStore(beforeStat = { awaitCancellation() })
        val job = launch(start = CoroutineStart.UNDISPATCHED) { store.test() }
        val key = store.writtenKeys.single()
        job.cancelAndJoin()

        assertEquals(listOf(key), store.deletedKeys)
        assertTrue(store.objects.isEmpty())
    }

    @Test
    fun `object keys reject absolute and escaping path forms`() {
        listOf(
            " ",
            "/absolute/object.zip",
            "../repo.zip",
            "snapshots/../../repo.zip",
            "snapshots/..",
            "./repo.zip",
            "snapshots//repo.zip",
            "snapshots/",
            "\\absolute\\object.zip",
            "snapshots\\..\\repo.zip",
            "C:/backup/repo.zip",
            "C:\\backup\\repo.zip",
            "C:backup/repo.zip",
            "snapshots/C:/repo.zip",
        ).forEach { value ->
            assertFailsWith<IllegalArgumentException>(value) {
                BackupObjectKey(value)
            }
        }
    }

    @Test
    fun `object key prefixes reject absolute and escaping path forms`() {
        listOf(
            "/absolute/",
            "../",
            "snapshots/../../",
            "snapshots/..",
            "./",
            "snapshots//",
            "\\absolute\\",
            "snapshots\\..\\",
            "C:/backup/",
            "C:\\backup\\",
            "C:backup/",
            "snapshots/C:/",
        ).forEach { value ->
            assertFailsWith<IllegalArgumentException>(value) {
                BackupObjectKeyPrefix(value)
            }
        }
    }

    @Test
    fun `test writes reads lists range reads and deletes probe`() = runTest {
        val store = ProbeFakeBackupObjectStore()

        val result = store.test()

        assertTrue(result.probeKey.value.startsWith("health-check/"))
        assertEquals(result.bytesWritten, result.bytesRead)
        assertEquals(true, result.listed)
        assertEquals(true, result.deleted)
        assertEquals(true, result.rangeRead)
        assertEquals(result.probeKey, store.writtenKeys.single())
        assertEquals(result.probeKey, store.deletedKeys.single())
        assertTrue(store.objects.isEmpty())
    }

    @Test
    fun `failed probe deletion is retried during cleanup without hiding the failure`() = runTest {
        val store = ProbeFakeBackupObjectStore(failFirstDelete = true)

        val error = assertFailsWith<IllegalStateException> { store.test() }

        assertEquals("Delete failed", error.message)
        val key = store.writtenKeys.single()
        assertEquals(listOf(key, key), store.deletedKeys)
        assertTrue(store.objects.isEmpty())
    }

    @Test
    fun `test reports verification failure when read bytes differ`() = runTest {
        val store = ProbeFakeBackupObjectStore(
            corruptFullRead = true,
        )

        val error = assertFailsWith<BackupObjectStoreException.VerificationFailed> {
            store.test()
        }

        assertEquals(BackupObjectStoreOperation.Test, error.operation)
        assertTrue(error.reason.contains("different bytes"))
        assertTrue(store.objects.isEmpty())
    }

    @Test
    fun `test cleans up probe after later verification failure`() = runTest {
        val store = ProbeFakeBackupObjectStore(
            omitProbeFromList = true,
        )

        val error = assertFailsWith<BackupObjectStoreException.VerificationFailed> {
            store.test()
        }

        val key = assertNotNull(error.key)
        assertTrue(error.reason.contains("list"))
        assertTrue(store.deletedKeys.contains(key))
        assertTrue(store.objects.isEmpty())
    }

    @Test
    fun `test cleans up published probe when atomic cleanup is incomplete`() = runTest {
        val store = ProbeFakeBackupObjectStore(
            cleanupIncomplete = true,
        )

        val error = assertFailsWith<BackupObjectStoreException.CleanupIncomplete> {
            store.test()
        }

        val key = store.writtenKeys.single()
        assertEquals(key, error.key)
        assertFalse(error.retryable)
        assertTrue(error.cause is AtomicCleanupIncompleteException)
        assertTrue(store.deletedKeys.contains(key))
        assertTrue(store.objects.isEmpty())
    }

    @Test
    fun `factory test closes opened store`() = runTest {
        val factory = ProbeFakeBackupObjectStoreFactory()

        factory.test(BackupStoreConfig.Local())

        assertEquals(1, factory.store.closeCalls)
    }
}

private class ProbeFakeBackupObjectStoreFactory : BackupObjectStoreFactory {
    val store = ProbeFakeBackupObjectStore()

    override suspend fun open(
        store: BackupStoreConfig,
    ): BackupObjectStore = this.store
}

internal class ProbeFakeBackupObjectStore(
    private val beforeStat: suspend () -> Unit = {},
    private val corruptFullRead: Boolean = false,
    private val omitProbeFromList: Boolean = false,
    private val cleanupIncomplete: Boolean = false,
    private val failFirstDelete: Boolean = false,
) : BackupObjectStore {
    val objects = mutableMapOf<BackupObjectKey, ByteArray>()
    val readKeys = mutableListOf<BackupObjectKey>()
    val writtenKeys = mutableListOf<BackupObjectKey>()
    val deletedKeys = mutableListOf<BackupObjectKey>()
    var closeCalls: Int = 0

    override val capabilities: BackupObjectStoreCapabilities = BackupObjectStoreCapabilities(
        atomicWholeObjectWrite = true,
        atomicReplace = true,
        rangeRead = true,
        strongReadAfterWrite = true,
        strongListAfterWrite = true,
    )

    override suspend fun stat(
        key: BackupObjectKey,
    ): BackupObjectInfo? = objects[key]?.let { data ->
        beforeStat()
        BackupObjectInfo(
            key = key,
            size = data.size.toLong(),
            updatedAt = null,
        )
    }

    override suspend fun read(
        key: BackupObjectKey,
        range: BackupByteRange?,
    ): Source {
        readKeys += key
        val data = objects[key]
            ?: throw BackupObjectStoreException.NotFound(
                key = key,
                operation = BackupObjectStoreOperation.Read,
            )
        val bytes = if (range != null) {
            val start = range.offset.toInt()
            val end = range.length
                ?.let { length -> start + length.toInt() }
                ?: data.size
            if (start > data.size || end > data.size) {
                throw BackupObjectStoreException.InvalidRange(
                    key = key,
                    range = range,
                )
            }
            data.copyOfRange(start, end)
        } else if (corruptFullRead) {
            data + 0
        } else {
            data
        }
        return Buffer().apply {
            write(bytes)
        }
    }

    override suspend fun write(
        key: BackupObjectKey,
        mode: BackupWriteMode,
        write: suspend (Sink) -> Unit,
    ): BackupObjectInfo {
        if (mode == BackupWriteMode.Create && key in objects) {
            throw BackupObjectStoreException.AlreadyExists(key)
        }

        val buffer = Buffer()
        write(buffer)
        val data = buffer.readByteArray()
        objects[key] = data
        writtenKeys += key
        return BackupObjectInfo(
            key = key,
            size = data.size.toLong(),
            updatedAt = null,
            atomicWriteReceipt = if (cleanupIncomplete) {
                AtomicWriteReceipt(
                    requestedSynchronization = SynchronizationPolicy.Required(
                        SyncLevel.ProcessAtomic,
                    ),
                    achievedSyncLevel = AchievedSyncLevel.ProcessAtomic,
                    cleanupIncomplete = true,
                )
            } else {
                null
            },
        )
    }

    override suspend fun list(
        prefix: BackupObjectKeyPrefix,
        cursor: BackupListCursor?,
    ): BackupObjectListPage {
        val items = objects
            .filterKeys { key ->
                key.value.startsWith(prefix.value) &&
                        !(omitProbeFromList && key.value.startsWith("health-check/"))
            }
            .map { (key, data) ->
                BackupObjectInfo(
                    key = key,
                    size = data.size.toLong(),
                    updatedAt = null,
                )
            }
            .sortedBy { it.key.value }
        return BackupObjectListPage(items)
    }

    override suspend fun delete(
        key: BackupObjectKey,
    ) {
        yield()
        deletedKeys += key
        if (failFirstDelete && deletedKeys.size == 1) error("Delete failed")
        objects.remove(key)
    }

    override suspend fun close() {
        closeCalls += 1
    }
}
