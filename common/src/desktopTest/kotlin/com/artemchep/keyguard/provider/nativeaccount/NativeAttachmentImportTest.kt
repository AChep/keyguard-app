package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.TransactionWithoutReturn
import com.artemchep.keyguard.common.exception.NativeFileTooLargeException
import com.artemchep.keyguard.common.exception.NativeFileUnreadableException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSink
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSource
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.usecase.CommitImportPlanResult
import com.artemchep.keyguard.common.usecase.ImportCommitStage
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.imports.selectItems
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_FILE_MAX_BYTES
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemoveNow
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.writeString
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeAttachmentImportTest {
    private val harness = NativeCommandsHarness()
    private val account = harness.account
    private val target = NativeImportTarget(harness)

    @AfterTest
    fun cleanUp() = runBlocking { harness.closeImportTarget() }

    @Test
    fun `one save preserves folders and file order and gives each occurrence a new blob`() = runBlocking {
        val bytes = Random(1).nextBytes(70_000)
        val source = NativeImportFiles(afterRead = {
            harness.blobs.sweep(account.accountId)
            assertEquals(2, account.count("nativeBlob"), "The sweep must leave both files in use.")
        }) { ref ->
            Buffer().apply { if (ref == "shared") write(bytes) }
        }
        val selected = mixedPlan().selectItems(setOf(0, 1, 2))
        val signed = harness.signed {
            val result = target.write(selected, source, folder = FolderInfo.New("Imported"))
            assertEquals(CommitImportPlanResult(3, 3), result)
        }
        assertEquals(1, signed.map { it.time }.distinct().size)
        assertEquals(setOf("shared", "empty"), source.requested)
        harness.blobs.sweep(account.accountId)
        val folders = account.database.folderQueries.getByAccountId(account.accountId).executeAsList()
            .associate { it.data_.name to it.data_ }
        val items = target.items().associateBy { it.name }
        val archived = items.getValue("Files")
        val trashed = items.getValue("Untitled")
        assertNotNull(archived.archivedDate)
        assertNotNull(trashed.deletedDate)
        assertEquals(folders.getValue("Work").folderId, folders.getValue("Child").parentId)
        assertEquals(folders.getValue("Child").folderId, archived.folderId)
        assertEquals(folders.getValue("Imported").folderId, trashed.folderId)
        assertEquals(folders.getValue("Work").folderId, items.getValue("Plain").folderId)
        assertTrue(items.getValue("Plain").attachments.isEmpty())
        val files = (archived.attachments + trashed.attachments).map { assertIs<BitwardenCipher.Attachment.Remote>(it) }
        assertEquals(listOf("same.txt", "same.txt", "copy.txt", "again.txt"), files.map { it.fileName })
        assertEquals(listOf(70_000L, 0L, 70_000L, 70_000L), files.map { it.size })
        assertEquals(4, files.map { it.keyBase64 }.toSet().size)
        assertEquals(4, files.map { it.url }.toSet().size)
        assertEquals(4, account.count("nativeBlob"))
        files.forEachIndexed { index, file ->
            assertContentEquals(if (index == 1) byteArrayOf() else bytes, target.read(file))
        }
    }

    @Test
    fun `a failure preparing an item stops before any folder or item is saved`() = runBlocking {
        val plan = nativeFilePlan("a")
        val item = plan.items.single()
        val invalid = item.copy(request = item.request.copy(type = null))
        assertFailsWith<IllegalStateException> {
            target.write(plan.copy(items = listOf(item, invalid)), NativeImportFiles { Buffer() })
        }
        assertEquals(listOf(1), target.failedItems)
        assertEquals(
            listOf(ImportCommitStage.Destination, ImportCommitStage.Attachments, ImportCommitStage.Prepare),
            target.stages,
        )
        target.assertEmpty()
    }

    @Test
    fun `a missing file fails the whole import and discards files already sealed`() = runBlocking {
        val source = object : ImportAttachmentSource {
            override suspend fun <T> extract(
                refs: Set<String>,
                sink: ImportAttachmentSink<T>,
            ) = mapOf("first" to sink.write("first", Buffer()))
        }
        assertFailsWith<NativeFileUnreadableException> {
            target.write(nativeFilePlan("first", "missing"), source)
        }
        assertEquals(listOf(0), target.failedItems)
        target.assertEmpty()
    }

    @Test
    fun `a late source failure exposes no path and discards every concurrent read`() = runBlocking {
        val source = NativeImportFiles(afterRead = {
            assertEquals(3, account.count("nativeBlob"))
            error("opening /private/documents/attachment.txt failed")
        }) { Buffer() }
        val error = assertFailsWith<NativeFileUnreadableException> {
            target.write(nativeFilePlan("a", "b", "c"), source)
        }
        assertNull(error.cause)
        assertTrue("private" !in error.message.orEmpty())
        assertTrue(target.failedItems.isEmpty())
        target.assertEmpty()
    }

    @Test
    fun `a source that cancels its own read reports a file error and discards every blob`() = runBlocking {
        val source = NativeImportFiles(afterRead = {
            throw CancellationException("aborted /private/file")
        }) { Buffer() }
        val failure = assertFailsWith<NativeFileUnreadableException> {
            target.write(nativeFilePlan("a", "b"), source)
        }
        assertNull(failure.cause)
        currentCoroutineContext().ensureActive()
        target.assertEmpty()
    }

    @Test
    fun `cancelling a read removes the sealed files without a sweep`() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val source = NativeImportFiles(afterRead = {
            ready.complete(Unit)
            awaitCancellation()
        }) { Buffer() }
        val job = launch { target.write(nativeFilePlan("a", "b"), source) }
        ready.await()
        assertEquals(2, account.count("nativeBlob"))
        job.cancelAndJoin()
        target.assertEmpty()
    }

    @Test
    fun `cancelling while the save waits for the database releases its sealed files`() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val manager = object : VaultDatabaseManager by harness.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = {
                waiting.complete(Unit)
                resume.await()
                harness.manager.mutate(tag, block).bind()
            }
        }
        val writer = NativeImportTarget(harness, modifyDatabase = testModifyDatabase(manager))
        val job = launch { writer.writeSavedFile() }
        try {
            withTimeout(5_000L) {
                waiting.await()
                assertEquals(1, account.count("nativeBlob"))
                job.cancelAndJoin()
            }
        } finally {
            resume.complete(Unit)
        }
        target.assertEmpty()
    }

    @Test
    fun `the native byte limit is inclusive for an unknown length`() = runBlocking {
        target.write(nativeFilePlan("large"), NativeImportFiles { Zeroes(NATIVE_FILE_MAX_BYTES).buffered() })
        val file = assertIs<BitwardenCipher.Attachment.Remote>(target.items().single().attachments.single())
        assertEquals(NATIVE_FILE_MAX_BYTES, file.size)
    }

    @Test
    fun `one extra byte fails even if the source declared a smaller file`() = runBlocking {
        val plan = nativeFilePlan("large")
        val item = plan.items.single()
        val understated = item.copy(attachments = listOf(item.attachments.single().copy(size = 1)))
        val source = NativeImportFiles { Zeroes(NATIVE_FILE_MAX_BYTES + 1).buffered() }
        assertFailsWith<NativeFileTooLargeException> {
            target.write(plan.copy(items = listOf(understated)), source)
        }
        assertEquals(listOf(0), target.failedItems)
        target.assertEmpty()
    }

    private fun mixedPlan(): ImportPlan {
        val plan = nativeFilePlan("deselected")
        val item = plan.items.single()
        val archived = item.copy(
            folderKey = "child",
            archived = true,
            attachments = listOf(
                ImportPlan.Attachment("shared", "same.txt", 1L),
                ImportPlan.Attachment("empty", "same.txt", null),
                ImportPlan.Attachment("shared", "copy.txt", null),
            ),
        )
        val trashed = item.copy(
            request = item.request.copy(title = " "),
            folderKey = null,
            trashed = true,
            attachments = listOf(ImportPlan.Attachment("shared", "again.txt", null)),
        )
        val plain = item.copy(request = item.request.copy(title = "Plain"), attachments = emptyList())
        return plan.copy(
            folders = plan.folders + ImportPlan.Folder("child", "work", "Child"),
            items = listOf(archived, trashed, plain, item),
        )
    }

    /** A bounded stream so the limit tests don't allocate a whole attachment. */
    private class Zeroes(private var remaining: Long) : RawSource {
        private val piece = ByteArray(8192)

        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            if (remaining == 0L) return -1L
            val count = minOf(remaining, byteCount, piece.size.toLong())
            sink.write(piece, 0, count.toInt())
            remaining -= count
            return count
        }

        override fun close() = Unit
    }
}

class NativeImportTransactionTest {
    private val harness = NativeCommandsHarness()
    private val account = harness.account
    private val changes = mutableListOf<String>()
    private var onChange: () -> Unit = {}
    private val queued = mutableListOf<String>()
    private var backupChanges = 0
    private val target = NativeImportTarget(
        harness,
        save = NativeAccountSave(
            harness.manager,
            testNativeCrypto,
            harness.clock,
            changed = {
                changes += it
                onChange()
            },
        ),
        modifyDatabase = testModifyDatabase(
            db = harness.manager,
            onQueueSync = { queued += it.id },
            onMarkBackupAsDirty = {
                currentCoroutineContext().ensureActive()
                backupChanges++
            },
        ),
    )

    @AfterTest
    fun cleanUp() = runBlocking { harness.closeImportTarget() }

    @Test
    fun `a database failure on the second item rolls back the entire save and both blobs`() = runBlocking {
        val trigger = """
            CREATE TEMP TRIGGER failImport AFTER INSERT ON cipher
            WHEN (SELECT COUNT(*) FROM cipher) = 2
            BEGIN SELECT RAISE(ABORT, 'second item failed'); END
        """.trimIndent()
        account.driver.execute(null, trigger, 0)
        val before = harness.entryIds()
        val plan = nativeFilePlan("shared")
        val failure = assertFails {
            target.write(plan.copy(items = plan.items + plan.items), NativeImportFiles { Buffer() })
        }
        assertTrue(generateSequence(failure) { it.cause }.any { "second item failed" in it.message.orEmpty() })
        assertEquals(ImportCommitStage.Save, target.stages.last())
        assertEquals(listOf(1), target.failedItems)
        assertEquals(before, harness.entryIds())
        assertTrue(changes.isEmpty())
        assertTrue(queued.isEmpty())
        assertEquals(0, backupChanges)
        target.assertEmpty()
    }

    @Test
    fun `a rollback after the last write still reports failure`() = runBlocking {
        val failing = object : Database by account.database {
            override fun transaction(
                noEnclosing: Boolean,
                body: TransactionWithoutReturn.() -> Unit,
            ) {
                account.database.transaction(noEnclosing) {
                    body()
                    rollback()
                }
                error("Commit failed")
            }
        }
        val writer = NativeImportTarget(
            harness,
            modifyDatabase = testModifyDatabase(SerializedTestDatabaseManager(failing)),
        )
        val failure = assertFailsWith<IllegalStateException> {
            writer.write(nativeFilePlan("a"), NativeImportFiles { Buffer() })
        }
        assertEquals("Commit failed", failure.message)
        assertTrue(writer.failedItems.isEmpty())
        target.assertEmpty()
    }

    @Test
    fun `a failed query notification after commit reports success and still tells sync`() = runBlocking {
        val result = target.writeWithObserverFailure(IllegalStateException("Item observer failed"))
        assertEquals(1, result.itemCount)
        assertEquals(1, result.folderCount)
        assertCommittedImport()
    }

    @Test
    fun `a sync notification failure after commit does not invite a duplicate import`() = runBlocking {
        onChange = { error("Sync failed") }
        val result = target.writeSavedFile()
        assertEquals(1, result.itemCount)
        assertCommittedImport()
    }

    @Test
    fun `a query listener cancelling itself leaves an active import successful`() = runBlocking {
        val result = target.writeWithObserverFailure(CancellationException("Cancelled before release"))
        assertEquals(1, result.itemCount)
        assertCommittedImport()
    }

    @Test
    fun `a sync callback cancelling itself leaves an active import successful`() = runBlocking {
        onChange = { throw CancellationException("Cancelled after commit") }
        val result = target.writeSavedFile()
        assertEquals(1, result.itemCount)
        assertCommittedImport()
    }

    @Test
    fun `cancellation of the fallback sync callback cannot undo a confirmed commit`() = runBlocking {
        onChange = { throw CancellationException("Sync cancelled") }
        val result = target.writeWithObserverFailure(IllegalStateException("Observer failed"))
        assertEquals(1, result.itemCount)
        assertCommittedImport()
    }

    @Test
    fun `caller cancellation at commit still queues sync and marks the backup once`() = runBlocking {
        val result = async {
            val caller = currentCoroutineContext().job
            onChange = { caller.cancel() }
            target.writeSavedFile()
        }
        assertFailsWith<CancellationException> { result.await() }
        assertCommittedImport()
    }

    @Test
    fun `a fatal observer error propagates and cleanup leaves the committed file intact`() = runBlocking {
        val failure = assertFailsWith<AssertionError> {
            target.writeWithObserverFailure(AssertionError("Observer failed"))
        }
        assertEquals("Observer failed", failure.message)
        target.assertSavedFile()
    }

    private suspend fun assertCommittedImport() {
        assertEquals(listOf(account.accountId), changes)
        assertEquals(listOf(account.accountId), queued)
        assertEquals(1, backupChanges)
        target.assertSavedFile()
    }
}

private suspend fun NativeImportTarget.assertSavedFile() {
    blobs.sweep(accountId)
    assertEquals(1, database.folderQueries.getByAccountId(accountId).executeAsList().size)
    assertEquals(1, database.nativeBlobQueries.getByAccountId(accountId).executeAsList().size)
    val file = items().single().attachments.single()
    assertEquals("saved", read(file).decodeToString())
}

private suspend fun NativeImportTarget.writeWithObserverFailure(failure: Throwable) =
    database.cipherQueries.getByAccountId(accountId).withFailingListener(failure) { writeSavedFile() }

private suspend fun NativeImportTarget.writeSavedFile() =
    write(nativeFilePlan("a"), NativeImportFiles { Buffer().apply { writeString("saved") } })

class NativeSharedAttachmentImportTest {
    private val host = shareableHost()
    private val guest = inviteGuest(host, "Guest")
    private val selected = host.hostCreate("Selected")
    private val grant = host.hostGrant(selected, guest.person, GrantLevel.Edit)
    private val writer = NativeImportTarget(guest)

    init {
        host.hostGrant(host.hostCreate("Other"), guest.person, GrantLevel.Edit)
        handOver(host, guest)
    }

    @AfterTest
    fun close() {
        listOf(host, guest).forEach { device ->
            device.driver.close()
            device.blobRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a guest imports files into the reviewed collection and the host receives the same item`() = runBlocking {
        val source = NativeImportFiles { Buffer().apply { writeString("shared") } }
        writer.write(nativeFilePlan("a"), source, collectionId = selected.toString())
        val item = writer.items().single()
        assertEquals(setOf(selected.toString()), item.collectionIds)
        assertEquals(host.token.account, item.organizationId)
        assertEquals("shared", writer.read(item.attachments.single()).decodeToString())
        handOver(guest, host)
        val received = NativeImportTarget(host).items().single()
        assertEquals(item.cipherId, received.cipherId)
        assertEquals(item.collectionIds, received.collectionIds)
        assertEquals(item.attachments, received.attachments)
    }

    @Test
    fun `revoking a grant during extraction never redirects the import to another collection`() = runBlocking {
        val source = NativeImportFiles(afterRead = {
            host.hostRemoveNow(RemovalTarget.Revoke(grant))
            handOver(host, guest)
        }) { Buffer() }
        val refusal = assertFailsWith<NativeSaveRefusedException> {
            writer.write(nativeFilePlan("a", "a"), source, collectionId = selected.toString())
        }
        assertEquals(NativeRefusal.NoSuchRow, refusal.reason)
        writer.assertEmpty()
    }
}
