package com.artemchep.keyguard.provider.nativeaccount

import arrow.core.Either
import com.artemchep.keyguard.common.exception.NativeAttachmentUnreadableException
import com.artemchep.keyguard.common.exception.NativeFileUnreadableException
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioUnit
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.download.DownloadProgress
import com.artemchep.keyguard.common.service.download.DownloadWriter
import com.artemchep.keyguard.common.service.download.NativeAttachmentSourceLoaderImpl
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestWatchdog
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadGarbageCollector
import com.artemchep.keyguard.provider.bitwarden.upload.assertKeyCleared
import com.artemchep.keyguard.provider.bitwarden.usecase.RemoveAccountByIdImpl
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_BLOB_MAX_BYTES
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_BLOB_MIN_BYTES
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_FILE_MAX_BYTES
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobWant
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobSizeFits
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobKeptBy
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.encoding.Base64
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The files of a native account: sealed into blobs on
 * the device outside the lock, listed by the item's save, opened piece by piece, kept while a
 * payload the device holds lists them, and removed with the account.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each rule of the files, and their helpers.
class NativeAccountFilesTest {
    private val files = createTempDirectory("native-files")

    // ---------------------------------------------------------------- the blob store

    @Test
    fun `sealing and opening give the file back`() = runBlocking {
        val harness = NativeCommandsHarness()
        val accountId = harness.account.accountId
        listOf(0, 1, 65_535, 65_536, 65_537, 200_000).forEach { size ->
            val bytes = Random(size).nextBytes(size)
            val sealed = harness.blobs.seal(accountId, Buffer().apply { write(bytes) })
            val pieces = maxOf(1, (size + 65_535) / 65_536)
            assertEquals(size.toLong(), sealed.fileSize)
            assertEquals(size + 16L * pieces, sealed.storedSize, "A blob of $size bytes.")
            assertEquals(nativeBlobStoredSize(size.toLong()), sealed.storedSize)

            val blob = blobPath(harness, sealed).readBytes()
            assertEquals(sealed.storedSize, blob.size.toLong())
            assertEquals(harness.account.primitives.wholeBlobId(blob), sealed.id, "The streamed id is the id.")
            val row = harness.account.database.nativeBlobQueries
                .getByBlobId(accountId, sealed.id.toByteArray())
                .executeAsOne()
            assertEquals(sealed.storedSize, row.size)

            assertContentEquals(bytes, readAll(harness.blobs.open(accountId, sealed.id, sealed.fileKey)))
            harness.blobs.release(listOf(sealed))
        }
        assertEquals(emptyList(), sealingDirectory(harness).listOrEmpty(), "Nothing is left being sealed.")
    }

    @Test
    fun `a piece changed, swapped, cut off or added fails, and nothing of it is handed on`() = runBlocking {
        val harness = NativeCommandsHarness()
        val accountId = harness.account.accountId
        val bytes = Random(1).nextBytes(200_000)
        val sealed = harness.blobs.seal(accountId, Buffer().apply { write(bytes) })
        val path = blobPath(harness, sealed)
        val blob = path.readBytes()
        val piece = 65_536 + 16
        val pieces = (0 until blob.size step piece).map { blob.copyOfRange(it, minOf(it + piece, blob.size)) }
        assertEquals(4, pieces.size)

        fun attempt(
            tampered: ByteArray,
            key: ByteArray = sealed.fileKey,
        ): ByteArray {
            path.writeBytes(tampered)
            val received = Buffer()
            val source = runBlocking { harness.blobs.open(accountId, sealed.id, key) }
            assertFailsWith<NativeAttachmentUnreadableException> {
                source.use { while (it.readAtMostTo(received, 8_192) != -1L) Unit }
            }
            return received.readByteArray()
        }

        // A piece changed: the pieces before it, and nothing of it.
        val changed = blob.copyOf().also { it[piece + 10] = (it[piece + 10] + 1).toByte() }
        assertContentEquals(bytes.copyOf(65_536), attempt(changed))
        // Two pieces swapped.
        val swapped = pieces[1] + pieces[0] + pieces[2] + pieces[3]
        assertEquals(0, attempt(swapped).size)
        // The last piece cut off: the blob ends early.
        val cut = pieces[0] + pieces[1] + pieces[2]
        assertContentEquals(bytes.copyOf(2 * 65_536), attempt(cut))
        // A piece added after the last.
        val added = blob + pieces[3]
        assertContentEquals(bytes.copyOf(3 * 65_536), attempt(added))
        // A wrong key.
        assertEquals(0, attempt(blob, key = ByteArray(32) { 1 }).size)
        // Nothing at all.
        assertEquals(0, attempt(ByteArray(0)).size)
        // As it was, it opens.
        path.writeBytes(blob)
        assertContentEquals(bytes, readAll(harness.blobs.open(accountId, sealed.id, sealed.fileKey)))
    }

    // ---------------------------------------------------------------- adding and removing

    @Test
    fun `an attachment added through the edit screen is sealed, listed and opens`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        val bytes = Random(7).nextBytes(70_000)
        val signed = harness.signed { writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", bytes)) }

        val attachment = attachmentOf(harness, row.cipherId)
        val blobId = checkNotNull(nativeBlobIdOf(attachment.url))
        assertEquals("a.txt", attachment.fileName)
        assertEquals(bytes.size.toLong(), attachment.size)
        assertEquals(32, Base64.decode(checkNotNull(attachment.keyBase64)).size)
        // The signed entry sets exactly the element, and its payload lists the blob as stored.
        signed.assertParts(setOf("/attachments/${attachment.id}"), known = setOf(attachment.id))
        val entry = harness.account.store().heldHeaders()
            .single { "/attachments/${attachment.id}" in it.header.change.set.map { path -> path.value } }
        val listed = checkNotNull(harness.account.store().payloadBlobs(entry.header.id)).single()
        assertEquals(blobId, listed.id)
        assertEquals(nativeBlobStoredSize(bytes.size.toLong()).toULong(), listed.size)
        assertEquals(
            listed.size.toLong(),
            harness.account.database.nativeBlobQueries.getByBlobId(harness.account.accountId, blobId.toByteArray())
                .executeAsOne().size,
        )
        assertContentEquals(bytes, open(harness, row.cipherId, attachment))
        // A rename is an edit of the element; the blob stays the same.
        harness.signed {
            val secret = writers.secretOf(row.cipherId)
            writers.save(
                row.cipherId,
                writers.edited(secret) {
                    copy(
                        attachments = attachments.map { (it as CreateRequest.Attachment.Remote).copy(name = "b.txt") }
                            .toPersistentList(),
                    )
                },
            )
        }.assertParts(setOf("/attachments/${attachment.id}"), known = setOf(attachment.id))
        assertEquals(blobId, nativeBlobIdOf(attachmentOf(harness, row.cipherId).url))
        assertEquals(listOf(blobId.toString()), blobFiles(harness))
    }

    @Test
    fun `a save handed back after sealing leaves no blob`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        val request = withFile(writers, row.cipherId, "a.txt", Random(3).nextBytes(10))
        // The item changes after the form read it.
        harness.add(noteRow("Other"))
        harness.account.save(
            NativeChange.Parts(
                row.cipherId,
                listOf(NativePartChange.Set("/name", text("Moved on"))),
            ),
        )
        assertFailsWith<StaleEditException> { writers.save(row.cipherId, request) }
        assertEquals(emptyList(), blobFiles(harness))
        assertEquals(emptyList(), sealingDirectory(harness).listOrEmpty())
        assertEquals(0L, harness.account.count("nativeBlob"))
        assertEquals(emptyList(), harness.stored(row.cipherId).attachments)
    }

    @Test
    fun `an attachment removed stays until the clock erases its payload`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(5).nextBytes(100)))
        val attachment = attachmentOf(harness, row.cipherId)
        val sync = sync(harness)

        val removedAt = harness.account.now
        harness.signed {
            val request = writers.edited(writers.secretOf(row.cipherId)) { copy(attachments = persistentEmpty()) }
            writers.save(row.cipherId, request)
        }.assertParts(emptySet(), deleted = setOf("/attachments/${attachment.id}"), known = setOf(attachment.id))
        assertEquals(emptyList(), harness.stored(row.cipherId).attachments)
        // A sync before the payload is erased keeps the file.
        sync.at(removedAt + 1.hours)
        assertEquals(1, blobFiles(harness).size)

        sync.at(removedAt + 29.days + 23.hours)
        assertEquals(1, blobFiles(harness).size, "Found due once: not erased yet.")
        sync.at(removedAt + 30.days + 1.minutes)
        assertEquals(emptyList(), blobFiles(harness))
        assertEquals(0L, harness.account.count("nativeBlob"))
    }

    @Test
    fun `deleting the item for good removes its blobs`() = runBlocking<Unit> {
        val writers = NativeWritersHarness(NativeCommandsHarness(newTestNativeAccount(password = PASSWORD)))
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        val kept = harness.add(noteRow("Kept"))
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(6).nextBytes(100)))
        writers.save(kept.cipherId, withFile(writers, kept.cipherId, "b.txt", Random(8).nextBytes(100)))
        val keptBlob = checkNotNull(nativeBlobIdOf(attachmentOf(harness, kept.cipherId).url))
        assertEquals(2, blobFiles(harness).size)

        val host = NativeHostStatements(
            db = harness.manager,
            crypto = testNativeCrypto,
            wrapping = NativeKeyWrapping(NoNativeHardwareKey()),
            clock = harness.clock,
            blobs = harness.blobs,
            sessions = NativeSessions(harness.manager, testNativeCrypto, harness.clock),
        )
        val purgedAt = harness.account.now
        val answer = host.purge(harness.account.accountId, listOf(harness.account.read(row.cipherId)), PASSWORD).bind()
        assertIs<NativeHostAnswer.Signed>(answer)
        assertNull(harness.account.cipher(row.cipherId))
        // The payload that lists the file is held for 30 days after the purge: the file stays.
        assertEquals(2, blobFiles(harness).size)
        assertEquals(2L, harness.account.count("nativeBlob"))

        val sync = sync(harness)
        sync.at(purgedAt + 29.days + 23.hours)
        assertEquals(2, blobFiles(harness).size, "Found due once: not erased yet.")
        sync.at(purgedAt + 30.days + 1.minutes)
        assertEquals(listOf(keptBlob.toString()), blobFiles(harness))
        assertEquals(1L, harness.account.count("nativeBlob"))
    }

    @Test
    fun `a copy whose source fails to close discards the new blob`() = runBlocking {
        withNativeImportTarget { target ->
            val source = object : RawSource by Buffer() {
                override fun close() = error("Closing the original failed")
            }
            val failure = assertFailsWith<IllegalStateException> {
                target.blobs.sealAndClose(target.accountId, source.buffered())
            }
            assertEquals("Closing the original failed", failure.message)
            target.assertEmpty()
        }
    }

    @Test
    fun `a failed notification during sealing leaves no unclaimed blob row`() = runBlocking {
        withNativeImportTarget { target ->
            val query = target.database.nativeBlobQueries.getByAccountId(target.accountId)
            val failure = assertFailsWith<IllegalStateException> {
                query.withFailingListener(IllegalStateException("Blob observer failed")) {
                    target.blobs.seal(target.accountId, Buffer())
                }
            }
            assertEquals("Blob observer failed", failure.message)
            target.assertEmpty()
        }
    }

    @Test
    fun `discard defers deletion to a sweep when it cannot check the vault`() = runBlocking {
        val harness = NativeCommandsHarness()
        try {
            val accountId = harness.account.accountId
            val blob = harness.blobs.seal(accountId, Buffer())
            val manager = assertIs<SerializedTestDatabaseManager>(harness.manager)
            manager.failNext("NativeBlobStore", IllegalStateException("Unavailable"))
            harness.blobs.discard(listOf(blob))
            assertKeyCleared(blob.fileKey)
            assertTrue(blobPath(harness, blob).exists())
            harness.blobs.sweep(accountId)
            assertFalse(blobPath(harness, blob).exists())
            assertEquals(0, harness.account.count("nativeBlob"))
        } finally {
            harness.closeImportTarget()
        }
    }

    @Test
    fun `discard clears every key and releases files for a sweep if the directory is unavailable`() = runBlocking {
        val available = AtomicBoolean(true)
        val harness = NativeCommandsHarness(onBlobDirectory = { check(available.get()) })
        val accountId = harness.account.accountId
        val files = List(2) { harness.blobs.seal(accountId, Buffer()) }
        available.set(false)
        harness.blobs.discard(files)
        files.forEach { assertKeyCleared(it.fileKey) }
        assertEquals(0, harness.account.count("nativeBlob"))
        available.set(true)
        harness.blobs.sweep(accountId)
        assertTrue(blobFiles(harness).isEmpty())
    }

    @Test
    fun `a sync deletes a blob file with no row and what no running sealing owns`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(9).nextBytes(100)))
        val listed = blobFiles(harness).single()
        // What an app killed in the middle leaves: a blob with no row, one with a row and no
        // item, and an operation's directory.
        val accountId = harness.account.accountId
        Files.write(blobDirectory(harness).resolve("ab".repeat(32)), byteArrayOf(1))
        val orphan = harness.blobs.seal(accountId, Buffer().apply { write(byteArrayOf(2)) })
        val unowned = sealingDirectory(harness).resolve("cd".repeat(16)).also { Files.createDirectories(it) }
        Files.write(unowned.resolve("blob"), byteArrayOf(3))
        // A sealing still running is not touched.
        val running = harness.blobs.seal(accountId, Buffer().apply { write(byteArrayOf(4)) })
        harness.blobs.release(listOf(orphan))

        sync(harness).at(harness.account.now)
        assertEquals(setOf(listed, running.id.toString()), blobFiles(harness).toSet())
        assertFalse(unowned.exists())
        harness.blobs.discard(listOf(running))
        assertEquals(listOf(listed), blobFiles(harness))
        assertEquals(1L, harness.account.count("nativeBlob"))
    }

    @Test
    fun `a blob opened to be handed by a call cancelled as it returns is not claimed, and a sweep takes it`() =
        runBlocking<Unit> {
            val armed = AtomicBoolean(false)
            var call: Job? = null
            val harness = NativeCommandsHarness(
                onBlobDirectory = { namespace ->
                    // The last point of suspension of the open: the rest of it runs, and its
                    // caller is cancelled as it returns.
                    if (namespace == BLOB_NAMESPACE && armed.compareAndSet(true, false)) checkNotNull(call).cancel()
                },
            )
            val accountId = harness.account.accountId
            val sealed = harness.blobs.seal(accountId, Buffer().apply { write(byteArrayOf(5, 6, 7)) })
            // No item lists it: a sweep takes it unless something holds it.
            harness.blobs.release(listOf(sealed))
            armed.set(true)
            val opening = launch(start = CoroutineStart.LAZY) { harness.blobs.openStored(accountId, sealed.id, 0L) }
            call = opening
            opening.start()
            opening.join()
            assertTrue(opening.isCancelled)
            assertFalse(armed.get(), "The open ran.")
            harness.blobs.sweep(accountId)
            assertEquals(emptyList(), blobFiles(harness), "The blob stayed claimed by a source nobody got.")
            assertEquals(0L, harness.account.count("nativeBlob"))
        }

    @Test
    fun `a sweep keeps the file of a blob a save sealed, wrote and released while it ran`() = runBlocking<Unit> {
        val gate = DirectoryGate(BLOB_NAMESPACE)
        val writers = NativeWritersHarness(NativeCommandsHarness(onBlobDirectory = gate::pass))
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        val bytes = Random(14).nextBytes(100)
        val request = withFile(writers, row.cipherId, "a.txt", bytes)

        // The sweep pauses between its steps: after the rows it knows of, before the files.
        gate.arm()
        val sweeping = async(Dispatchers.Default) { harness.blobs.sweep(harness.account.accountId) }
        gate.reached.await()
        writers.save(row.cipherId, request)
        val attachment = attachmentOf(harness, row.cipherId)
        gate.go.complete(Unit)
        sweeping.await()

        assertEquals(listOf(checkNotNull(nativeBlobIdOf(attachment.url)).toString()), blobFiles(harness))
        assertContentEquals(bytes, open(harness, row.cipherId, attachment))
    }

    @Test
    fun `a file that cannot be read fails with an error that names nothing`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        val missing = files.resolve("secret-name.txt")
        val local = CreateRequest.Attachment.Local(
            id = newCipherId(),
            uri = leParseUri(missing.toUri().toString()),
            name = "secret-name.txt",
            size = 1,
        )
        val request = writers.edited(writers.secretOf(row.cipherId)) {
            copy(attachments = (attachments + local).toPersistentList())
        }
        val error = assertFailsWith<NativeFileUnreadableException> { writers.save(row.cipherId, request) }
        assertFalse("secret-name" in error.toString(), "The error names no file.")
        assertNull(error.cause)
        assertEquals(emptyList(), blobFiles(harness))
        assertEquals(emptyList(), harness.stored(row.cipherId).attachments)
    }

    @Test
    fun `attachments put in another order sign their order`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(15).nextBytes(10)))
        writers.save(row.cipherId, withFile(writers, row.cipherId, "b.txt", Random(16).nextBytes(10)))
        val before = harness.stored(row.cipherId).attachments
        assertEquals(2, before.size)

        harness.signed {
            val request = writers.edited(writers.secretOf(row.cipherId)) {
                copy(attachments = attachments.reversed().toPersistentList())
            }
            writers.save(row.cipherId, request)
        }.assertParts(setOf("/attachments"), known = before.mapTo(mutableSetOf()) { it.id })
        assertEquals(before.map { it.id }.reversed(), harness.stored(row.cipherId).attachments.map { it.id })
    }

    // ---------------------------------------------------------------- copying

    @Test
    fun `a copy seals each file again into a new blob under a new key`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        val bytes = Random(11).nextBytes(66_000)
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", bytes))
        val original = attachmentOf(harness, row.cipherId)
        val before = harness.stored(row.cipherId)

        harness.signed {
            writers.copyCipher(mapOf(row.cipherId to writers.ownership(harness.account.accountId))).bind()
        }
        val copyId = harness.account.rows("SELECT cipherId FROM cipher WHERE accountId = ?", 1)
            .single { it != row.cipherId }
        val copied = attachmentOf(harness, copyId)
        assertNotEquals(original.url, copied.url)
        assertNotEquals(original.keyBase64, copied.keyBase64)
        assertEquals(original.fileName, copied.fileName)
        assertEquals(original.size, copied.size)
        assertEquals(before, harness.stored(row.cipherId), "The first item is untouched.")
        assertEquals(2, blobFiles(harness).size)
        assertContentEquals(bytes, open(harness, row.cipherId, original))
        assertContentEquals(bytes, open(harness, copyId, copied))
    }

    @Test
    fun `a copy whose item changed while its files were sealed again is handed back, and its blobs go`() =
        runBlocking<Unit> {
            val armed = AtomicBoolean(false)
            var whileSealing: suspend () -> Unit = {}
            val writers = NativeWritersHarness(
                NativeCommandsHarness(
                    onBlobDirectory = { namespace ->
                        if (namespace == SEALING_NAMESPACE && armed.compareAndSet(true, false)) whileSealing()
                    },
                ),
            )
            val harness = writers.harness
            val row = harness.add(noteRow("Note"))
            writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(15).nextBytes(1_000)))
            val original = attachmentOf(harness, row.cipherId)
            // While the copy seals the file again, a change of the item arrives: its element renamed.
            whileSealing = {
                val before = harness.stored(row.cipherId)
                val after = before.copy(attachments = listOf(original.copy(fileName = "b.txt")))
                val change = NativeChange.Rows(before, after, setOf("/attachments"))
                harness.nativeSave(harness.account.accountId, NativeSave(listOf(change))).bind()
            }
            armed.set(true)

            assertFailsWith<NativeItemChangedException> {
                writers.copyCipher(mapOf(row.cipherId to writers.ownership(harness.account.accountId))).bind()
            }
            assertFalse(armed.get(), "The item changed while the file was sealed again.")
            assertEquals(
                listOf(row.cipherId),
                harness.account.rows("SELECT cipherId FROM cipher WHERE accountId = ?", 1),
            )
            assertEquals("b.txt", attachmentOf(harness, row.cipherId).fileName)
            assertEquals(listOf(checkNotNull(nativeBlobIdOf(original.url)).toString()), blobFiles(harness))
            assertEquals(1L, harness.account.count("nativeBlob"))
        }

    @Test
    fun `a copy whose item was replaced by another account's of the same id while its files were sealed again fails`() =
        runBlocking<Unit> {
            val armed = AtomicBoolean(false)
            var whileSealing: suspend () -> Unit = {}
            val writers = NativeWritersHarness(
                NativeCommandsHarness(
                    onBlobDirectory = { namespace ->
                        if (namespace == SEALING_NAMESPACE && armed.compareAndSet(true, false)) whileSealing()
                    },
                ),
            )
            val harness = writers.harness
            val accountId = harness.account.accountId
            val row = harness.add(noteRow("Of A"))
            writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(16).nextBytes(1_000)))
            val original = attachmentOf(harness, row.cipherId)
            // While the copy seals the file again, A's row goes, and another account's item of the
            // same id is written.
            whileSealing = {
                harness.account.database.cipherQueries.deleteByCipherId(row.cipherId)
                harness.addKeePass("keepass", noteRow("Of another account").copy(cipherId = row.cipherId))
            }
            armed.set(true)

            assertFailsWith<NativeItemChangedException> {
                writers.copyCipher(mapOf(row.cipherId to writers.ownership(accountId))).bind()
            }
            assertFalse(armed.get(), "The row was replaced while the file was sealed again.")
            assertEquals(emptyList(), harness.account.rows("SELECT cipherId FROM cipher WHERE accountId = ?", 1))
            assertEquals(listOf(checkNotNull(nativeBlobIdOf(original.url)).toString()), blobFiles(harness))
            assertEquals(1L, harness.account.count("nativeBlob"))
        }

    // ---------------------------------------------------------------- what another device lists

    @Test
    fun `a size no blob can have gets no row, is never fetched, and does not open`() = runBlocking<Unit> {
        val harness = NativeCommandsHarness()
        val account = harness.account
        val accountId = account.accountId
        val sizes = listOf(
            0uL,
            NATIVE_BLOB_MIN_BYTES.toULong() - 1uL,
            NATIVE_BLOB_MIN_BYTES.toULong(),
            NATIVE_BLOB_MAX_BYTES.toULong(),
            NATIVE_BLOB_MAX_BYTES.toULong() + 1uL,
            ULong.MAX_VALUE,
        )
        assertEquals(nativeBlobStoredSize(NATIVE_FILE_MAX_BYTES), NATIVE_BLOB_MAX_BYTES)
        val ids = sizes.map { Id.of(testNativeCrypto.randomBytes(32)) }
        val paths = sizes.map { "/attachments/${newCipherId()}" }
        // A payload of another device that lists each with its size.
        account.write(
            WritePlace.Collection(account.collection),
            newItemId(),
            1uL,
            listOf(value("/type", "\"SecureNote\""), value("/name", "\"Files\"")) + paths.map { value(it, "{}") },
            blobs = paths.indices.associate { paths[it] to listOf(BlobRef(ids[it], sizes[it])) },
        )
        // The smallest blob is wanted by the rule; the largest gets a row when it is opened.
        assertEquals(listOf(ids[2]), blobRows(harness).keys.toList())
        sizes.indices.forEach { index ->
            if (nativeBlobSizeFits(sizes[index])) {
                assertEquals(NativeBlobWant.Wanted, harness.blobs.wantOnDemand(accountId, ids[index]))
            } else {
                assertFailsWith<NativeAttachmentUnreadableException>("${sizes[index]}") {
                    harness.blobs.wantOnDemand(accountId, ids[index])
                }
            }
        }
        assertEquals(setOf(ids[2], ids[3]), blobRows(harness).keys)
        // Rows of such sizes that a listing left before are not fetched.
        listOf(4, 5).forEach { index ->
            account.database.nativeBlobQueries.insert(
                accountId = accountId,
                blobId = ids[index].toByteArray(),
                size = sizes[index].toLong(),
                state = NativeBlobState.WANTED,
                keptBy = NativeBlobKeptBy.RULE,
            )
            assertNull(harness.blobs.beginFetch(accountId, ids[index]))
        }
        // The largest is fetched at its size, and no byte beyond it is written.
        val fetch = assertNotNull(harness.blobs.beginFetch(accountId, ids[3]))
        assertEquals(NATIVE_BLOB_MAX_BYTES, fetch.size)
        harness.blobs.abandonFetch(fetch)
    }

    // ---------------------------------------------------------------- handing and fetching

    @Test
    fun `a blob handed from far into it is opened there, and nothing before it is read`() = runBlocking<Unit> {
        val harness = NativeCommandsHarness()
        val accountId = harness.account.accountId
        // Its file is one that never ends, where a device has one: read from its start to an
        // offset 64 GiB in, it would take minutes to reach it.
        val endless = Path.of("/dev/zero")
        if (!endless.exists()) return@runBlocking
        val sealed = harness.blobs.seal(accountId, Buffer().apply { write(Random(16).nextBytes(100)) })
        val path = blobPath(harness, sealed)
        Files.delete(path)
        Files.createSymbolicLink(path, endless)
        try {
            val reading = CoroutineScope(Dispatchers.IO).async {
                checkNotNull(harness.blobs.openStored(accountId, sealed.id, 64L shl 30)).use { it.readByteArray(4) }
            }
            val read = withTimeoutOrNull(5_000) { reading.await() }
            assertContentEquals(ByteArray(4), read)
        } finally {
            harness.blobs.discard(listOf(sealed))
        }
    }

    @Test
    fun `a fetched blob moved into place before its row said held is kept by the sweep and by a fetch`() =
        runBlocking<Unit> {
            val writers = NativeWritersHarness()
            val harness = writers.harness
            val accountId = harness.account.accountId
            val row = harness.add(noteRow("Note"))
            val bytes = Random(17).nextBytes(70_000)
            writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", bytes))
            val attachment = attachmentOf(harness, row.cipherId)
            val id = checkNotNull(nativeBlobIdOf(attachment.url))
            val path = blobDirectory(harness).resolve(id.toString())
            val database = harness.account.database

            // A fetch moved the whole file into the blob directory, and the process ended before
            // its row said held.
            fun crashed() = database.nativeBlobQueries.updateState(NativeBlobState.WANTED, accountId, id.toByteArray())

            crashed()
            harness.blobs.sweep(accountId)
            assertEquals(NativeBlobState.HELD, blobRows(harness)[id])
            assertTrue(path.exists())

            crashed()
            assertNull(harness.blobs.beginFetch(accountId, id), "There is nothing to fetch.")
            assertEquals(NativeBlobState.HELD, blobRows(harness)[id])
            assertContentEquals(bytes, open(harness, row.cipherId, attachment))

            // A file there whose bytes are not the blob's goes, and the fetch begins from zero.
            crashed()
            path.writeBytes(ByteArray(path.toFile().length().toInt()))
            val fetch = assertNotNull(harness.blobs.beginFetch(accountId, id))
            assertEquals(0L, fetch.received)
            assertFalse(path.exists())
            harness.blobs.abandonFetch(fetch)
        }

    @Test
    fun `a sweep keeps the file of a blob a fetch marked held between the sweep's read and its claim`() =
        runBlocking<Unit> {
            val writers = NativeWritersHarness()
            val harness = writers.harness
            val accountId = harness.account.accountId
            val row = harness.add(noteRow("Note"))
            val bytes = Random(18).nextBytes(70_000)
            writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", bytes))
            val attachment = attachmentOf(harness, row.cipherId)
            val id = checkNotNull(nativeBlobIdOf(attachment.url))
            val path = blobDirectory(harness).resolve(id.toString())
            val database = harness.account.database
            // A fetch moved the whole file in; the sweep reads the row as wanted.
            database.nativeBlobQueries.updateState(NativeBlobState.WANTED, accountId, id.toByteArray())
            var marked = false
            harness.blobs.beforeSweepClaim = { claimed ->
                if (claimed == id && !marked) {
                    // The fetch marks it held and lets its claim go, before the sweep claims it.
                    marked = true
                    database.nativeBlobQueries.markHeld(0L, accountId, id.toByteArray())
                }
            }
            harness.blobs.sweep(accountId)
            assertTrue(marked)
            assertEquals(NativeBlobState.HELD, blobRows(harness)[id])
            assertTrue(path.exists(), "The sweep deleted the file of a blob its row says is held.")
            assertContentEquals(bytes, open(harness, row.cipherId, attachment))
        }

    @Test
    fun `a sweep leaves a whole moved file whose fetch another holds, and keeps it once that fetch is over`() =
        runBlocking<Unit> {
            val writers = NativeWritersHarness()
            val harness = writers.harness
            val accountId = harness.account.accountId
            val row = harness.add(noteRow("Note"))
            val bytes = Random(20).nextBytes(70_000)
            writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", bytes))
            val attachment = attachmentOf(harness, row.cipherId)
            val id = checkNotNull(nativeBlobIdOf(attachment.url))
            val path = blobDirectory(harness).resolve(id.toString())
            val database = harness.account.database
            // A fetch moved the whole file in, and its row does not say held yet.
            database.nativeBlobQueries.updateState(NativeBlobState.WANTED, accountId, id.toByteArray())
            val aside = Files.createTempDirectory("native-blob-aside").resolve(id.toString())
            var fetch: com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobFetch? = null
            harness.blobs.beforeSweepClaim = { claimed ->
                if (claimed == id && fetch == null) {
                    // Between the sweep's read and its claim, a fetch claims the blob's fetch and
                    // holds it without owning the blob: it found no file in place, and one is
                    // moved in while it runs.
                    Files.move(path, aside)
                    fetch = assertNotNull(harness.blobs.beginFetch(accountId, id))
                    Files.move(aside, path)
                }
            }
            harness.blobs.sweep(accountId)
            val held = assertNotNull(fetch)
            assertTrue(path.exists(), "The sweep deleted a whole moved file while a fetch of it was claimed.")
            harness.blobs.abandonFetch(held)
            harness.blobs.sweep(accountId)
            assertEquals(NativeBlobState.HELD, blobRows(harness)[id])
            assertContentEquals(bytes, open(harness, row.cipherId, attachment))
        }

    @Test
    fun `a sweep keeps a blob fetched on demand whose file was moved in before a crash`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val accountId = harness.account.accountId
        val row = harness.add(noteRow("Note"))
        val bytes = Random(19).nextBytes(70_000)
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", bytes))
        val attachment = attachmentOf(harness, row.cipherId)
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        val path = blobDirectory(harness).resolve(id.toString())
        val database = harness.account.database
        // Fetched on demand: the whole file was moved in, and the process ended before its row
        // said held. Nobody waits for it now.
        val blobs = database.nativeBlobQueries
        val size = checkNotNull(blobs.getByBlobId(accountId, id.toByteArray()).executeAsOneOrNull()).size
        blobs.deleteByBlobId(accountId, id.toByteArray())
        blobs.insert(accountId, id.toByteArray(), size, NativeBlobState.WANTED, NativeBlobKeptBy.DEMAND)
        harness.blobs.sweep(accountId)
        assertEquals(NativeBlobState.HELD, blobRows(harness)[id])
        assertTrue(path.exists(), "The sweep dropped the row, then the file, of a blob that was here.")
        assertContentEquals(bytes, open(harness, row.cipherId, attachment))
    }

    /**
     * Another item lists the blob 16 bytes short, and the row took that size. A fetch at it
     * failed; one at the size the item lists moved the whole file in, and the process ended
     * before the row took that size and said held. The sweep and a fetch each keep the file,
     * and mark the row held at the file's size, kept as it was: by the rule, or on demand.
     */
    @Test
    fun `a blob fetched at another listed size and moved in before a crash is kept at that size`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val accountId = harness.account.accountId
        val listed = listedShort(writers, seed = 22)
        val (id, size) = listed.id to listed.size
        val short = size - 16
        val path = blobDirectory(harness).resolve(id.toString())
        val blobs = harness.account.database.nativeBlobQueries
        listOf(NativeBlobKeptBy.RULE, NativeBlobKeptBy.DEMAND).forEach { keptBy ->
            fun crashed() {
                blobs.deleteByBlobId(accountId, id.toByteArray())
                blobs.insert(accountId, id.toByteArray(), short, NativeBlobState.WANTED, keptBy)
            }

            fun assertKept(by: String) {
                val kept = assertNotNull(blobs.getByBlobId(accountId, id.toByteArray()).executeAsOneOrNull(), by)
                val expected = listOf(NativeBlobState.HELD, size, keptBy)
                assertEquals(expected, listOf(kept.state, kept.size, kept.keptBy), by)
                assertTrue(path.exists(), "$by deleted the whole file.")
            }

            crashed()
            harness.blobs.sweep(accountId)
            assertKept("The sweep, $keptBy")
            crashed()
            assertNull(harness.blobs.beginFetch(accountId, id), "There is nothing to fetch.")
            assertKept("A fetch, $keptBy")
        }
        assertContentEquals(listed.bytes, open(harness, listed.cipherId, listed.attachment))
    }

    /**
     * As above, but the process ended after the fetch at the size the item lists closed its file
     * and before it moved it in: the whole file is in the sealing directory, and no other device
     * is up to fetch it from again. A fetch, and the sweep, each move it in and mark the row held
     * at the file's size, kept as it was: by the rule, or on demand.
     */
    @Test
    fun `a blob fetched whole at another listed size and not moved in before a crash is kept at that size`() =
        runBlocking<Unit> {
            val writers = NativeWritersHarness()
            val harness = writers.harness
            val accountId = harness.account.accountId
            val listed = listedShort(writers, seed = 23)
            val (id, size) = listed.id to listed.size
            val path = blobDirectory(harness).resolve(id.toString())
            val staged = sealingDirectory(harness).resolve("fetch-$id")
            val blobs = harness.account.database.nativeBlobQueries
            listOf(NativeBlobKeptBy.RULE, NativeBlobKeptBy.DEMAND).forEach { keptBy ->
                fun crashed() {
                    blobs.deleteByBlobId(accountId, id.toByteArray())
                    blobs.insert(accountId, id.toByteArray(), size - 16, NativeBlobState.WANTED, keptBy)
                    Files.createDirectories(staged.parent)
                    Files.move(path, staged)
                }

                fun assertKept(by: String) {
                    val kept = assertNotNull(blobs.getByBlobId(accountId, id.toByteArray()).executeAsOneOrNull(), by)
                    val expected = listOf(NativeBlobState.HELD, size, keptBy)
                    assertEquals(expected, listOf(kept.state, kept.size, kept.keptBy), by)
                    assertTrue(path.exists(), "$by lost the whole file.")
                    assertFalse(staged.exists(), "$by left the file in the sealing directory.")
                }

                crashed()
                assertNull(harness.blobs.beginFetch(accountId, id), "There is nothing to fetch.")
                assertKept("A fetch, $keptBy")
                crashed()
                harness.blobs.sweep(accountId)
                assertKept("The sweep, $keptBy")
            }
            assertContentEquals(listed.bytes, open(harness, listed.cipherId, listed.attachment))
        }

    // ---------------------------------------------------------------- removing the account

    @Test
    fun `removing the account deletes both of its directories`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(12).nextBytes(100)))
        Files.createDirectories(sealingDirectory(harness).resolve("ef".repeat(16)))
        assertTrue(blobDirectory(harness).exists())
        assertTrue(sealingDirectory(harness).exists())

        val cleanup = NativeAccountCleanup(harness.manager, FileServiceImpl(), NoNativeHardwareKey(), harness.blobs)
        RemoveAccountByIdImpl(
            db = harness.manager,
            fileService = FileServiceImpl(),
            backups = noBackups(),
            watchdog = UploadTestWatchdog,
            markBackupAsDirty = UploadTestMarkBackupAsDirty,
            pendingUploadGarbageCollector = NoPendingUploads,
            offlineAttachmentReconciler = NoOfflineAttachments,
            nativeAccountCleanup = cleanup,
            nativeSessions = NativeSessions(harness.manager, testNativeCrypto, harness.clock),
        )(setOf(AccountId(harness.account.accountId))).bind()

        assertFalse(blobDirectory(harness).exists())
        assertFalse(sealingDirectory(harness).exists())
        assertEquals(0L, harness.account.count("nativeCleanup"))
    }

    @Test
    fun `a removal an interruption left deletes both directories when it is finished`() = runBlocking<Unit> {
        val writers = NativeWritersHarness()
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", Random(13).nextBytes(100)))
        val cleanup = NativeAccountCleanup(harness.manager, FileServiceImpl(), NoNativeHardwareKey(), harness.blobs)
        // The transaction that removes the account's rows writes the list; the app is killed
        // before it deletes anything.
        harness.account.database.transaction {
            cleanup.record(harness.account.database, harness.account.token)
            harness.account.database.accountQueries.deleteByAccountId(harness.account.accountId)
        }
        assertTrue(blobDirectory(harness).exists())
        assertFalse(cleanup.isFinished(harness.account.database, harness.account.token.account))

        cleanup.finish().bind()
        assertFalse(blobDirectory(harness).exists())
        assertFalse(sealingDirectory(harness).exists())
        assertTrue(cleanup.isFinished(harness.account.database, harness.account.token.account))
    }

    // ---------------------------------------------------------------- helpers

    /** A file saved on its item, and its blob, which another item lists 16 bytes short as well. */
    private class ListedShort(
        val cipherId: String,
        val bytes: ByteArray,
        val attachment: BitwardenCipher.Attachment.Remote,
        val id: Id,
        /** The blob's size as stored, which the file's own item lists. */
        val size: Long,
    )

    /** A file of 70,000 bytes from [seed], saved on a new item; then another item lists its blob 16 bytes short. */
    private suspend fun listedShort(
        writers: NativeWritersHarness,
        seed: Int,
    ): ListedShort {
        val harness = writers.harness
        val row = harness.add(noteRow("Note"))
        val bytes = Random(seed).nextBytes(70_000)
        writers.save(row.cipherId, withFile(writers, row.cipherId, "a.txt", bytes))
        val attachment = attachmentOf(harness, row.cipherId)
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        val size = checkNotNull(
            harness.account.database.nativeBlobQueries
                .getByBlobId(harness.account.accountId, id.toByteArray())
                .executeAsOneOrNull(),
        ).size
        val other = "/attachments/${newCipherId()}"
        harness.account.write(
            WritePlace.Collection(harness.account.collection),
            newItemId(),
            1uL,
            listOf(value("/type", "\"SecureNote\""), value("/name", "\"Other\""), value(other, "{}")),
            blobs = mapOf(other to listOf(BlobRef(id, (size - 16).toULong()))),
        )
        return ListedShort(row.cipherId, bytes, attachment, id, size)
    }

    /** The edit form's request for [cipherId] with the file [bytes], named [name], picked. */
    private fun withFile(
        writers: NativeWritersHarness,
        cipherId: String,
        name: String,
        bytes: ByteArray,
    ): CreateRequest {
        val file = Files.createTempFile(files, "file", ".bin").also { it.writeBytes(bytes) }
        val local = CreateRequest.Attachment.Local(
            id = newCipherId(),
            uri = leParseUri(file.toUri().toString()),
            name = name,
            size = bytes.size.toLong(),
        )
        return writers.edited(writers.secretOf(cipherId)) {
            copy(attachments = (attachments + local).toPersistentList())
        }
    }

    private fun persistentEmpty() = emptyList<CreateRequest.Attachment>().toPersistentList()

    private fun attachmentOf(
        harness: NativeCommandsHarness,
        cipherId: String,
    ): BitwardenCipher.Attachment.Remote = assertIs<BitwardenCipher.Attachment.Remote>(
        harness.stored(cipherId).attachments.single(),
    )

    /** Opens [attachment] of [cipherId] as a download does: by its blob, with the key the row holds. */
    private suspend fun open(
        harness: NativeCommandsHarness,
        cipherId: String,
        attachment: BitwardenCipher.Attachment.Remote,
    ): ByteArray {
        val source = DownloadAttachmentRequestData.NativeSource(
            blobId = checkNotNull(nativeBlobIdOf(attachment.url)).toString(),
            expectedSize = attachment.size,
        )
        val request = DownloadAttachmentRequestData(
            localCipherId = cipherId,
            remoteCipherId = cipherId,
            attachmentId = attachment.id,
            source = source,
            name = attachment.fileName,
            encryptionKey = null,
        )
        val output = Buffer()
        val complete = NativeAttachmentSourceLoaderImpl(harness.manager, harness.blobs)
            .fileLoader(request, source, DownloadWriter.SinkWriter(output))
            .last()
        assertIs<Either.Right<String?>>(assertIs<DownloadProgress.Complete>(complete).result)
        return output.readByteArray()
    }

    private fun readAll(source: RawSource): ByteArray {
        val output = Buffer()
        source.use { while (it.readAtMostTo(output, 8_192) != -1L) Unit }
        return output.readByteArray()
    }

    private fun blobPath(
        harness: NativeCommandsHarness,
        sealed: NativeSealedBlob,
    ): Path = blobDirectory(harness).resolve(sealed.id.toString())

    private fun blobDirectory(harness: NativeCommandsHarness): Path =
        runBlocking { harness.blobs.blobDirectory(harness.account.accountId).path.toJavaPath() }

    private fun sealingDirectory(harness: NativeCommandsHarness): Path =
        runBlocking { harness.blobs.sealingDirectory(harness.account.accountId).path.toJavaPath() }

    private fun com.artemchep.keyguard.util.io.LocalPath.toJavaPath(): Path = Path.of(toKotlinxIoPath().toString())

    /** The state of each row of `nativeBlob` of the account, by its blob. */
    private fun blobRows(harness: NativeCommandsHarness): Map<Id, String> = harness.account.database.nativeBlobQueries
        .getByAccountId(harness.account.accountId)
        .executeAsList()
        .associate { Id.of(it.blobId) to it.state }

    private fun blobFiles(harness: NativeCommandsHarness): List<String> =
        blobDirectory(harness).listOrEmpty().map { it.fileName.toString() }.sorted()

    private fun Path.listOrEmpty(): List<Path> = if (exists()) listDirectoryEntries() else emptyList()

    /** The sync of the account at a clock the test sets. */
    private class Sync(private val harness: NativeCommandsHarness) {
        var now: Instant = harness.account.now

        val sync = SyncByNativeAccountTokenImpl(
            db = harness.manager,
            crypto = testNativeCrypto,
            clock = object : Clock {
                override fun now(): Instant = now
            },
            blobs = harness.blobs,
        )

        suspend fun at(at: Instant) {
            now = at
            sync(harness.account.token).bind()
        }
    }

    private fun sync(harness: NativeCommandsHarness) = Sync(harness)

    /**
     * Pauses the first request for a directory of [namespace] once armed, until [go]: a step of
     * the blob store held between two others.
     */
    private class DirectoryGate(private val namespace: String) {
        private val armed = AtomicBoolean(false)
        val reached = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()

        fun arm() = armed.set(true)

        suspend fun pass(namespace: String) {
            if (namespace != this.namespace || !armed.compareAndSet(true, false)) return
            reached.complete(Unit)
            go.await()
        }
    }

    private object NoPendingUploads : PendingUploadGarbageCollector {
        override fun invoke(accountId: String): IO<Unit> = ioUnit()

        override fun purge(accountId: String): IO<Unit> = ioUnit()
    }

    private object NoOfflineAttachments : OfflineAttachmentReconciler {
        override fun launch(scope: CoroutineScope): Job = error("Not used by this test")

        override fun reconcile(
            accountId: String?,
            resetAttempts: Boolean,
        ): IO<Unit> = ioUnit()

        override fun purge(accountId: String): IO<Unit> = ioUnit()
    }

    private companion object {
        const val PASSWORD = "password"

        /** The namespace of the blob directory, beside the pending uploads. */
        const val BLOB_NAMESPACE = "native_blobs"

        /** The namespace of the directory of files being sealed. */
        const val SEALING_NAMESPACE = "native_sealing"
    }
}

/** The format's one-shot reference for the streaming id. */
internal fun Primitives.wholeBlobId(bytes: ByteArray): Id = Id.of(hash("id/blob", bytes))
