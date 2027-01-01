package com.artemchep.keyguard.provider.nativeaccount.sync

import arrow.core.Either
import com.artemchep.keyguard.common.exception.NativeAttachmentElsewhereException
import com.artemchep.keyguard.common.exception.NativeCopyFileElsewhereException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.BLOB_ASKS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.nativeaccount.NativeImportFiles
import com.artemchep.keyguard.provider.nativeaccount.NativeImportTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_RULE_FILE_MAX_BYTES
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobFetchReason
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobKeptByRule
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.nativeFilePlan
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.openAsDownload
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.testNativeAttachmentStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import com.artemchep.keyguard.provider.nativeaccount.wholeBlobId
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.encoding.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlin.time.TimeSource

/**
 * The files of a native account between its devices: devices on real databases, joined by
 * streams in memory, with real blob files in temporary directories. By default a file of at most 4 MiB
 * goes to every device; a larger one is fetched when it is opened; a blob is kept only once its
 * id checks; a peer that misbehaves gets nothing of it kept.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each rule of the files between devices, and their helpers.
class NativeBlobSyncTest {
    // ---------------------------------------------------------------- by the rule

    @Test
    fun `the device limit counts plaintext and on demand skips even empty files`() {
        for (rule in NativeAttachmentDownloads.entries) {
            val limit = rule.maxBytes
            assertEquals(limit > 0, nativeBlobKeptByRule(nativeBlobStoredSize(limit), rule))
            assertFalse(nativeBlobKeptByRule(nativeBlobStoredSize(limit + 1), rule))
        }
    }

    @Test
    fun `a live rule change downloads skipped files and lowering it preserves replicas and originals`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        runBlocking { b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.OnDemand) }
        b.restart()
        val item = a.addItemWithFiles("New", "one" to ByteArray(100), "two" to ByteArray(1024 * 1024 + 1))
        settle(listOf(a, b))
        val (one, two) = attachmentsOf(b, item.cipherId).map { checkNotNull(nativeBlobIdOf(it.url)) }
        assertNull(blobRow(b, one))
        assertNull(blobRow(b, two))
        withLink(a, b) {
            b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.UpTo1MiB)
            withTimeout(10_000) { while (!b.blobs.isHeld(b.accountId, one)) delay(10) }
            assertNull(blobRow(b, two))
            assertTrue(NativeBlobOnDemand(b.sessions).fetch(b.accountId, two))
            assertEquals("held" to "demand", blobRow(b, two))
            b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.All)
            assertEquals("held" to "rule", blobRow(b, two))
            b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.OnDemand)
        }
        b.now += 25.hours
        runBlocking { b.blobs.sweep(b.accountId) }
        assertTrue(blobFile(b, one).exists())
        assertTrue(blobFile(b, two).exists())
        val original = b.addItemWithFiles("Local", "local" to ByteArray(23))
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(b, original.cipherId).single().url))
        assertEquals("held" to "pinned", blobRow(b, id))
        val other = a.database.accountQueries.getByAccountId(a.accountId).executeAsOne().data_ as NativeAccountToken
        assertEquals(NativeAttachmentDownloads.UpTo4MiB, other.attachmentDownloads)
    }

    @Test
    fun `a newer vault format still allows local reads but no peer fetches`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        runBlocking { b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.OnDemand) }
        val bytes = Random(55).nextBytes(128)
        val here = b.addItemWithFiles("Local", "here" to bytes)
        val away = a.addItemWithFiles("Remote", "away" to Random(56).nextBytes(128))
        settle(listOf(a, b))
        val local = attachmentsOf(b, here.cipherId).single()
        val remote = attachmentsOf(b, away.cipherId).single()
        b.locked { database ->
            val token = database.accountQueries.getByAccountId(b.accountId).executeAsOne().data_ as NativeAccountToken
            database.accountQueries.insert(accountId = b.accountId, data = token.copy(format = 2uL))
        }
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(open(b, here.cipherId, local)).value)
        val missing = open(b, away.cipherId, remote)
        assertIs<NativeAttachmentElsewhereException>(assertIs<Either.Left<Throwable>>(missing).value)
        assertNull(blobRow(b, checkNotNull(nativeBlobIdOf(remote.url))))
    }

    @Test
    fun `sync repairs missing originals only under the current device limit`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val file = a.addItemWithFiles("Local", "test" to Random(54).nextBytes(100_000))
        val attachment = attachmentsOf(a, file.cipherId).single()
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        settle(listOf(a, b))
        assertTrue(blobFile(b, id).exists())
        blobFile(a, id).deleteExisting()
        assertIs<Either.Left<Throwable>>(open(a, file.cipherId, attachment, stallMillis = 200))
        assertEquals("wanted" to "pinned", blobRow(a, id))
        assertTrue(runBlocking { id in a.blobs.wantedByRule(a.accountId) })
        runBlocking { a.downloadSettings.set(a.accountId, NativeAttachmentDownloads.OnDemand) }
        settle(listOf(a, b))
        assertFalse(blobFile(a, id).exists())
        runBlocking { a.downloadSettings.set(a.accountId, NativeAttachmentDownloads.UpTo1MiB) }
        settle(listOf(a, b))
        assertEquals("held" to "pinned", blobRow(a, id))
        assertEquals(id, a.primitives.wholeBlobId(blobFile(a, id).readBytes()))
    }

    @Test
    fun clearTemporaryCopyKeepsTheListingAndAllowsAnotherFetch() = runBlocking {
        val (a, b, id) = pairWithFile()
        b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.OnDemand)
        withLink(a, b) { assertTrue(NativeBlobOnDemand(b.sessions).fetch(b.accountId, id)) }
        val usage = NativeStorageUsage(b.manager)
        val stored = assertNotNull(usage.details(b.accountId).first())
        val file = stored.files.single()
        assertEquals("a.bin", file.attachment?.fileName)
        val entries = setOf(assertNotNull(file.cacheEntry))
        // A stream was opened after the screen read the file.
        b.blobs.withHold(b.accountId, id) {
            assertEquals(0, b.blobs.clearCache(b.accountId, entries))
            assertTrue(blobFile(b, id).exists())
        }
        assertEquals(1, b.blobs.clearCache(b.accountId, entries))
        assertFalse(blobFile(b, id).exists())
        assertTrue(blobFile(a, id).exists())
        val after = assertNotNull(usage.details(b.accountId).first())
        assertEquals(0L, after.usage.files)
        assertEquals(1, after.usage.elsewhere)
        assertEquals(stored.usage.items, after.usage.items)
        withLink(a, b) { assertTrue(NativeBlobOnDemand(b.sessions).fetch(b.accountId, id)) }
        assertTrue(blobFile(b, id).exists())
        assertEquals(0, b.blobs.clearCache(b.accountId, entries))
    }

    @Test
    fun `lowering the limit withdraws queued fetches but leaves manual opens available`() {
        val (a, b, id) = pairWithFile()
        runBlocking {
            b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.OnDemand)
            assertTrue(b.blobs.wantedByRule(b.accountId).isEmpty())
            assertNull(b.blobs.beginFetch(b.accountId, id))
        }
        settle(listOf(a, b))
        assertFalse(blobFile(b, id).exists())
        withLink(a, b) {
            assertTrue(NativeBlobOnDemand(b.sessions).fetch(b.accountId, id))
        }
        assertEquals("held" to "demand", blobRow(b, id))
    }

    @Test
    fun `lowering the device limit pauses a running automatic download`() {
        val (a, b, id) = pairWithFile(size = 4 * 1024 * 1024)
        val lowered = CompletableDeferred<Unit>()
        b.onBlobPiece = { _, _, _, _ ->
            if (!lowered.isCompleted) {
                b.downloadSettings.set(b.accountId, NativeAttachmentDownloads.OnDemand)
                lowered.complete(Unit)
            }
        }
        settle(listOf(a, b))
        assertTrue(lowered.isCompleted)
        assertFalse(blobFile(b, id).exists())
        assertTrue(runBlocking { b.blobs.wantedByRule(b.accountId) }.isEmpty())
        withLink(a, b) { assertTrue(NativeBlobOnDemand(b.sessions).fetch(b.accountId, id)) }
    }

    @Test
    fun `imported files sync by size and open on another device`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val small = Random(1).nextBytes(200_000)
        val large = Random(2).nextBytes(NATIVE_RULE_FILE_MAX_BYTES.toInt() + 1)
        val target = NativeImportTarget(a)
        val source = NativeImportFiles { ref -> Buffer().apply { write(if (ref == "small") small else large) } }
        runBlocking { target.write(nativeFilePlan("small", "large"), source) }
        val item = target.items().single()
        settle(listOf(a, b))
        assertSynced(a, b)

        val (first, second) = attachmentsOf(b, item.cipherId)
        assertEquals("small", first.fileName)
        assertEquals("large", second.fileName)
        assertEquals("held" to "rule", blobRow(b, checkNotNull(nativeBlobIdOf(first.url))))
        assertContentEquals(small, assertIs<Either.Right<ByteArray>>(open(b, item.cipherId, first)).value)
        val id = checkNotNull(nativeBlobIdOf(second.url))
        assertEquals("held" to "pinned", blobRow(a, id))
        assertNull(blobRow(b, id))
        val opened = withLink(a, b) { open(b, item.cipherId, second, stallMillis = 20_000) }
        assertContentEquals(large, assertIs<Either.Right<ByteArray>>(opened).value)
    }

    @Test
    fun `a file of 12 bytes and one of 200,000 reach the other device, check and open`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val small = Random(1).nextBytes(12)
        val large = Random(2).nextBytes(200_000)
        val item = a.addItemWithFiles("Files", "small.txt" to small, "large.bin" to large)
        settle(listOf(a, b))
        assertSynced(a, b)

        val attachments = attachmentsOf(b, item.cipherId)
        assertEquals(listOf(small, large).map { it.size.toLong() }, attachments.map { it.size })
        listOf(small, large).zip(attachments).forEach { (bytes, attachment) ->
            val id = checkNotNull(nativeBlobIdOf(attachment.url))
            val file = blobFile(b, id)
            assertTrue(file.exists(), "B holds the blob.")
            assertEquals(nativeBlobStoredSize(bytes.size.toLong()), file.fileSize())
            assertEquals(id, b.primitives.wholeBlobId(file.readBytes()), "Its id checks.")
            assertEquals("held" to "rule", blobRow(b, id))
            assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(open(b, item.cipherId, attachment)).value)
        }
        assertEquals(emptyList(), sealingFiles(b), "Nothing is left being fetched.")
    }

    @Test
    fun `a file above 4 MiB is fetched when it is opened, and fails in its bound with its device away`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(3).nextBytes(4 * 1024 * 1024 + 1)
        val item = a.addItemWithFiles("Large", "large.bin" to bytes)
        settle(listOf(a, b))
        val attachment = attachmentsOf(b, item.cipherId).single()
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        assertNull(blobRow(b, id), "A larger file is not wanted by the sync.")
        assertFalse(blobFile(b, id).exists())
        assertEquals("held" to "pinned", blobRow(a, id), "Pinned on the device that added it.")

        val opened = withLink(a, b) { open(b, item.cipherId, attachment, stallMillis = 20_000) }
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
        assertEquals("held" to "demand", blobRow(b, id))
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))

        // With A away, another large file does not open, within its bound.
        val other = a.addItemWithFiles("Other", "other.bin" to Random(4).nextBytes(4 * 1024 * 1024 + 100))
        settle(listOf(a, b))
        val away = attachmentsOf(b, other.cipherId).single()
        val started = TimeSource.Monotonic.markNow()
        val failed = open(b, other.cipherId, away, stallMillis = 500)
        assertIs<NativeAttachmentElsewhereException>(assertIs<Either.Left<Throwable>>(failed).value)
        assertTrue(started.elapsedNow().inWholeMilliseconds < 10_000, "It fails in its bound.")
        assertFalse(blobFile(b, checkNotNull(nativeBlobIdOf(away.url))).exists())

        // When it was used is kept with its row: written when it was fetched, and when it is
        // opened an hour or more after that was written.
        val fetchedAt = assertNotNull(usedAt(b, id))
        b.now += 30.minutes
        assertIs<Either.Right<ByteArray>>(open(b, item.cipherId, attachment))
        assertEquals(fetchedAt, usedAt(b, id))
        b.now += 1.hours
        assertIs<Either.Right<ByteArray>>(open(b, item.cipherId, attachment))
        val openedAt = assertNotNull(usedAt(b, id))
        assertTrue(openedAt > fetchedAt)
        // A new start keeps it a day after it was used, and not longer.
        b.restart()
        b.now = Instant.fromEpochMilliseconds(openedAt) + 23.hours
        runBlocking { b.blobs.sweep(b.accountId) }
        assertEquals("held" to "demand", blobRow(b, id))
        b.now += 2.hours
        runBlocking { b.blobs.sweep(b.accountId) }
        assertNull(blobRow(b, id))
        assertFalse(blobFile(b, id).exists())
    }

    @Test
    fun `a complete staged file opens offline after restart before the first sync`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(5).nextBytes(5 * 1024 * 1024)
        val item = a.addItemWithFiles("Local", "local.bin" to bytes)
        settle(listOf(a, b))
        val attachment = attachmentsOf(b, item.cipherId).single()
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        runBlocking {
            b.blobs.wantOnDemand(b.accountId, id)
            val fetch = checkNotNull(b.blobs.beginFetch(b.accountId, id, reason = NativeBlobFetchReason.Manual))
            fetch.write(blobFile(a, id).readBytes())
            b.blobs.pauseFetch(fetch)
        }
        b.restart()
        assertEquals(id, b.primitives.wholeBlobId(sealingFiles(b).single().readBytes()))
        val opened = open(b, item.cipherId, attachment, stallMillis = 500)
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
        assertEquals("held" to "demand", blobRow(b, id))
        assertTrue(sealingFiles(b).isEmpty())
    }

    @Test
    fun `an offline open joins a sweep or another open already recovering its file`() {
        for (sweep in listOf(true, false)) {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val item = a.addItemWithFiles("Local", "local.bin" to Random(5).nextBytes(5 * 1024 * 1024))
            settle(listOf(a, b))
            val id = checkNotNull(nativeBlobIdOf(attachmentsOf(b, item.cipherId).single().url))
            runBlocking {
                b.blobs.wantOnDemand(b.accountId, id)
                val fetch = checkNotNull(b.blobs.beginFetch(b.accountId, id, reason = NativeBlobFetchReason.Manual))
                fetch.write(blobFile(a, id).readBytes())
                b.blobs.pauseFetch(fetch)
                b.restart()
                val claimed = CompletableDeferred<Unit>()
                val waiting = CompletableDeferred<Unit>()
                b.blobs.onRecoveryClaim = { _, owner ->
                    if (owner) {
                        claimed.complete(Unit)
                        waiting.await()
                    } else {
                        waiting.complete(Unit)
                    }
                }
                suspend fun fetchFile() =
                    b.sessions.fetchOnDemand(b.accountId, id, NATIVE_BLOB_STALL_MILLIS) { _, _ -> }

                withTimeout(10_000) {
                    val first = launch {
                        if (sweep) b.blobs.sweep(b.accountId) else assertTrue(fetchFile())
                    }
                    claimed.await()
                    assertTrue(fetchFile())
                    first.join()
                }
                assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
            }
        }
    }

    @Test
    fun `an immediate reopen on the same link passes abandoned ranges of that file`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(6).nextBytes(5 * 1024 * 1024)
        val item = a.addItemWithFiles("Retry", "large.bin" to bytes)
        settle(listOf(a, b))
        val file = attachmentsOf(b, item.cipherId).single()
        val id = checkNotNull(nativeBlobIdOf(file.url))
        val started = CompletableDeferred<Unit>()
        runBlocking(Dispatchers.Default) {
            val running = link(a, b, AtomicLong(), writeDelayMillis = 10)
            try {
                val first = launch {
                    b.sessions.fetchOnDemand(b.accountId, id, NATIVE_BLOB_STALL_MILLIS) { received, _ ->
                        if (received > 0) started.complete(Unit)
                    }
                }
                withTimeout(10_000) { started.await() }
                first.cancelAndJoin()
                // Wait for the receiver to pause, without waiting for the giver to drain.
                withTimeout(5_000) { while (!b.sessions.isSettled(b.accountId, a.device)) delay(1) }
                val sent = running.link.a.bytes.get()
                val firstPiece = CompletableDeferred<Long>()
                b.onBlobPiece = { _, _, _, _ -> firstPiece.complete(running.link.a.bytes.get() - sent) }
                val result = open(b, item.cipherId, file, stallMillis = 5_000)
                assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(result).value)
                assertTrue(firstPiece.isCompleted)
                assertTrue(firstPiece.await() < BLOB_RANGE_BYTES, "The retry drained an abandoned range first")
            } finally {
                running.link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `a second open on one peer stays queued while the first makes progress`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val item = a.addItemWithFiles(
            "Queue",
            "one.bin" to Random(5).nextBytes(5 * 1024 * 1024),
            "two.bin" to Random(6).nextBytes(5 * 1024 * 1024),
        )
        settle(listOf(a, b))
        val (one, two) = attachmentsOf(b, item.cipherId).map { checkNotNull(nativeBlobIdOf(it.url)) }
        val started = CompletableDeferred<Unit>()
        runBlocking(Dispatchers.Default) {
            val running = link(a, b, AtomicLong(), writeDelayMillis = 10)
            try {
                val first = async {
                    b.sessions.fetchOnDemand(b.accountId, one, NATIVE_BLOB_STALL_MILLIS) { received, _ ->
                        if (received > 0) started.complete(Unit)
                    }
                }
                withTimeout(10_000) { started.await() }
                // Each file takes about two seconds, longer than the second open's stall bound.
                var sawBytes = false
                val second = b.sessions.fetchOnDemand(b.accountId, two, 1_000) { received, _ ->
                    if (!sawBytes && received > 0) {
                        assertEquals("held" to "demand", blobRow(b, one))
                        sawBytes = true
                    }
                }
                assertTrue(first.await())
                assertTrue(second)
                assertTrue(sawBytes)
                for (id in listOf(one, two)) {
                    assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
                }
            } finally {
                running.link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `an open interrupts a background fetch and the background file resumes afterwards`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(13).nextBytes(5 * 1024 * 1024)
        val item = a.addItemWithFiles(
            "Queue",
            "auto.bin" to Random(12).nextBytes(3 * 1024 * 1024),
            "open.bin" to bytes,
        )
        b.blobsOn = false
        b.restart()
        settle(listOf(a, b))
        b.blobsOn = true
        b.restart()
        val files = attachmentsOf(b, item.cipherId)
        val auto = checkNotNull(nativeBlobIdOf(files.first { it.fileName == "auto.bin" }.url))
        val demanded = files.first { it.fileName == "open.bin" }
        val started = CompletableDeferred<Unit>()
        b.onBlobPiece = { _, id, _, _ -> if (id == auto) started.complete(Unit) }
        runBlocking(Dispatchers.Default) {
            val running = link(a, b, AtomicLong(), writeDelayMillis = 20)
            try {
                withTimeout(15_000) { started.await() }
                // The next open can pass unsent ranges, but cannot pass encoded frames.
                // Only one two-frame message may be waiting on this slow stream.
                val pending = checkNotNull(a.sessions.backlog(a.accountId, b.device)).first
                assertTrue(pending <= 2, "The open would wait behind $pending background frames")
                val opened = open(b, item.cipherId, demanded, stallMillis = 2_000)
                assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
                assertFalse(b.blobs.isHeld(b.accountId, auto))
                withTimeout(15_000) { while (!b.blobs.isHeld(b.accountId, auto)) delay(10) }
                assertEquals(auto, b.primitives.wholeBlobId(blobFile(b, auto).readBytes()))
            } finally {
                running.link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `cancelling the last open releases the partial file and stops asking for more`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val item = a.addItemWithFiles("Cancelled", "large.bin" to Random(5).nextBytes(5 * 1024 * 1024))
        settle(listOf(a, b))
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(b, item.cipherId).single().url))
        val started = CompletableDeferred<Unit>()
        val joined = CompletableDeferred<Unit>()
        val firstCancelled = AtomicBoolean()
        val continued = CompletableDeferred<Unit>()
        runBlocking(Dispatchers.Default) {
            val counter = AtomicLong()
            val running = link(a, b, counter, writeDelayMillis = 8)
            try {
                val first = launch {
                    b.sessions.fetchOnDemand(b.accountId, id, NATIVE_BLOB_STALL_MILLIS) { received, _ ->
                        if (received > 0) started.complete(Unit)
                    }
                }
                withTimeout(15_000) { started.await() }
                val second = launch {
                    b.sessions.fetchOnDemand(b.accountId, id, NATIVE_BLOB_STALL_MILLIS) { _, _ ->
                        if (firstCancelled.get()) continued.complete(Unit) else joined.complete(Unit)
                    }
                }
                withTimeout(15_000) { joined.await() }
                first.cancelAndJoin()
                firstCancelled.set(true)
                withTimeout(15_000) { continued.await() }
                second.cancelAndJoin()
                withTimeout(15_000) { awaitQuiet(counter, running) }
                assertFalse(b.blobs.isHeld(b.accountId, id))
                val resumed = assertNotNull(b.blobs.beginFetch(b.accountId, id, reason = NativeBlobFetchReason.Manual))
                try {
                    assertTrue(resumed.received in 1 until BLOB_RANGE_BYTES * BLOB_RANGES_UNDER_WAY)
                } finally {
                    b.blobs.pauseFetch(resumed)
                }
            } finally {
                running.link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun `a session cut in the middle of a blob goes on from where it stopped in the next`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(5).nextBytes(3 * 1024 * 1024)
        val item = a.addItemWithFiles("Cut", "cut.bin" to bytes)
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        val size = nativeBlobStoredSize(bytes.size.toLong())

        // The first session is cut once B has a megabyte of the blob.
        runBlocking(Dispatchers.Default) {
            val cut = CompletableDeferred<Long>()
            val counter = AtomicLong()
            val running = link(a, b, counter, writeDelayMillis = 1)
            b.onBlobPiece = { _, _, received, _ ->
                if (received >= 1024 * 1024 && !cut.isCompleted) {
                    running.link.cut()
                    cut.complete(received)
                }
            }
            withTimeout(60_000) { cut.await() }
            running.jobs.forEach { it.join() }
        }
        assertFalse(blobFile(b, id).exists())
        assertEquals("wanted" to "rule", blobRow(b, id))
        val partial = sealingFiles(b).single()
        val stopped = partial.fileSize()
        assertTrue(stopped in 1 until size, "Part of the blob came: $stopped of $size.")
        // A sweep between the sessions keeps it.
        runBlocking { b.blobs.sweep(b.accountId) }
        assertEquals(stopped, partial.fileSize())

        // The next session asks from where the first stopped.
        a.restart()
        b.restart()
        val first = AtomicLong(-1)
        b.onBlobPiece = { _, _, received, _ -> first.compareAndSet(-1, received) }
        settle(listOf(a, b))
        assertTrue(first.get() > stopped, "The next session went on from $stopped, not from 0: ${first.get()}.")
        assertEquals("held" to "rule", blobRow(b, id))
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
        val reopened = open(b, item.cipherId, attachmentsOf(b, item.cipherId).single())
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(reopened).value)
    }

    // ---------------------------------------------------------------- a peer that misbehaves

    @Test
    fun `a wrong byte keeps nothing, and the blob is fetched from another device`() {
        val (a, b, id) = pairWithFile()
        val c = pairDevice(a, "C")
        settle(listOf(a, c))
        assertTrue(blobFile(c, id).exists())
        val flipped = AtomicBoolean(false)
        val ends = runTampered(a, b) { message ->
            if (message is SessionMessage.BlobData && flipped.compareAndSet(false, true)) {
                val bytes = message.bytes.toByteArray().also { it[100] = (it[100] + 1).toByte() }
                listOf(message.copy(bytes = PublicBytes(bytes)))
            } else {
                listOf(message)
            }
        }
        assertTrue(flipped.get())
        assertFalse(ends[b.name] is NativeSessionEnd.Closed, "The transfer ends; the session goes on.")
        assertFalse(blobFile(b, id).exists(), "Nothing of it is kept.")
        assertEquals(emptyList(), sealingFiles(b))
        assertEquals("wanted" to "rule", blobRow(b, id))

        settle(listOf(b, c))
        assertEquals("held" to "rule", blobRow(b, id))
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
    }

    @Test
    fun `a range that was not asked ends the session, and nothing of it is kept`() {
        val (a, b, id) = pairWithFile()
        var seen = 0
        val ends = runTampered(a, b) { message ->
            if (message is SessionMessage.BlobData && ++seen == 2) {
                listOf(message.copy(from = message.from + 1uL))
            } else {
                listOf(message)
            }
        }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Unasked), ends[b.name])
        assertNothingKept(a, b, id)
    }

    @Test
    fun `more bytes than were asked end the session, and nothing of them is kept`() {
        val (a, b, id) = pairWithFile()
        val ends = runTampered(a, b) { message ->
            if (message is SessionMessage.BlobData && message.bytes.size < BLOB_DATA_BYTES) {
                listOf(message.copy(bytes = PublicBytes(message.bytes.toByteArray() + ByteArray(10))))
            } else {
                listOf(message)
            }
        }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Unasked), ends[b.name])
        assertNothingKept(a, b, id)
    }

    @Test
    fun `bytes after the end of a range end the session, and are not kept`() {
        val (a, b, id) = pairWithFile()
        val ends = runTampered(a, b) { message ->
            if (message is SessionMessage.BlobData && message.bytes.size < BLOB_DATA_BYTES) {
                val end = message.from + message.bytes.size.toULong()
                listOf(message, SessionMessage.BlobData(message.transfer, end, PublicBytes(ByteArray(16))))
            } else {
                listOf(message)
            }
        }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Unasked), ends[b.name])
        // The blob was whole before them: it is kept as it checks, and nothing after it.
        assertEquals("held" to "rule", blobRow(b, id))
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
    }

    @Test
    fun `bytes with no ask end the session, and are not kept`() {
        val (a, b, id) = pairWithFile()
        val ends = runTampered(a, b) { message ->
            if (message is SessionMessage.Hello) {
                val unasked = SessionMessage.BlobData(PublicBytes(ByteArray(16) { 7 }), 0uL, PublicBytes(ByteArray(32)))
                listOf(message, unasked)
            } else {
                listOf(message)
            }
        }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Unasked), ends[b.name])
        assertFalse(blobFile(b, id).exists())
        assertEquals(emptyList(), sealingFiles(b))
    }

    @Test
    fun `a blob whose earlier part does not check is fetched again from zero, and its giver is not blamed`() {
        val (a, b, id) = pairWithFile()
        // What an earlier fetch left: bytes that are not the blob's, from some other device.
        val partial = sealingDirectory(b).resolve("fetch-$id")
        partial.parent.createDirectories()
        partial.writeBytes(Random(14).nextBytes(1_000))
        runQuiet(a, b)
        assertEquals("held" to "rule", blobRow(b, id))
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
    }

    @Test
    fun `a blob listed with a wrong size and then the right one is fetched, and its giver is not blamed`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(15).nextBytes(100_000)
        val item = a.addItemWithFiles("Files", "a.bin" to bytes)
        val attachment = attachmentsOf(a, item.cipherId).single()
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        val size = nativeBlobStoredSize(bytes.size.toLong())
        // A later change of the item lists its blob 16 bytes short, as a device that got it wrong might.
        val path = "/attachments/${attachment.id}"
        a.locked { database ->
            val store = a.store()
            val key = store.blobItems(id).single()
            val value = store.listing(id)
                .flatMap { store.payloadValues(it.header.id).orEmpty() }
                .first { it.path == path }
            checkNotNull(a.testAccount).write(
                WritePlace.Collection(checkNotNull(key.collection)),
                key.item,
                a.now.toEpochMilliseconds().toULong(),
                listOf(value),
                blobs = mapOf(path to listOf(BlobRef(id, (size - 16).toULong()))),
            )
            database.transaction { NativeAccountRows(database, a.store(), a.primitives).rebuild(a.now) }
        }
        // B took the wrong listing first: its row has that size.
        b.locked { database ->
            database.nativeBlobQueries.insert(b.accountId, id.toByteArray(), size - 16, NativeBlobState.WANTED, "rule")
        }
        runQuiet(a, b)
        assertEquals("held" to "rule", blobRow(b, id))
        assertEquals(size, blobFile(b, id).fileSize())
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(open(b, item.cipherId, attachment)).value)
    }

    @Test
    fun `a peer that answered none is asked again after a minute, then after twice as long, also in a new session`() {
        val (a, b, id) = pairWithFile()
        // A answers every ask with "none".
        a.blobsOn = false
        a.restart()
        val asks = AtomicLong()
        fun session(): Long {
            asks.set(0)
            runBlocking(Dispatchers.Default) {
                val counter = AtomicLong()
                val running = link(b, a, counter) { message ->
                    if (message is SessionMessage.BlobAsk) asks.incrementAndGet()
                    listOf(message)
                }
                awaitQuiet(counter, running)
                running.link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
            return asks.get()
        }
        assertEquals(1, session())
        assertEquals(0, session(), "A reconnect does not ask again at once.")
        b.now += 61.seconds
        assertEquals(1, session())
        b.now += 61.seconds
        assertEquals(0, session(), "The second time it waits two minutes.")
        b.now += 60.seconds
        assertEquals(1, session())
        assertEquals("wanted" to "rule", blobRow(b, id))

        // The wait doubles up to an hour.
        var now = Instant.fromEpochMilliseconds(0)
        val fetches = NativeBlobFetches(
            object : Clock {
                override fun now(): Instant = now
            },
        )
        listOf(1, 2, 4, 8, 16, 32, 60, 60).forEach { minutes ->
            fetches.backOff(b.accountId, id, a.device)
            now += minutes.minutes - 1.seconds
            assertTrue(fetches.isBackedOff(b.accountId, id, a.device), "$minutes")
            now += 1.seconds
            assertFalse(fetches.isBackedOff(b.accountId, id, a.device), "$minutes")
        }
    }

    @Test
    fun `a giver that stops answering lets the blob go, and another device hands it`() {
        val (a, b, id) = pairWithFile()
        val c = pairDevice(a, "C")
        b.blobsOn = false
        b.restart()
        settle(listOf(a, b, c))
        assertTrue(blobFile(c, id).exists())
        assertEquals("wanted" to "rule", blobRow(b, id))
        b.blobsOn = true
        b.fetchStallMillis = 300
        b.restart()

        runBlocking(Dispatchers.Default) {
            // A takes B's ask and never answers it.
            val asked = CompletableDeferred<Unit>()
            val counter = AtomicLong()
            val stalling = link(a, b, counter) { message ->
                if (message is SessionMessage.BlobData) {
                    asked.complete(Unit)
                    emptyList()
                } else {
                    listOf(message)
                }
            }
            withTimeout(10_000) { asked.await() }
            val giving = link(c, b, counter)
            try {
                withTimeout(10_000) { while (blobRow(b, id) != "held" to "rule") delay(10) }
            } finally {
                listOf(stalling, giving).forEach { running ->
                    running.link.cut()
                    running.jobs.forEach { it.cancelAndJoin() }
                }
            }
        }
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
    }

    @Test
    fun `a peer whose resumed blob does not check gets one start from zero, then is backed off`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(21).nextBytes(3 * 1024 * 1024)
        val item = a.addItemWithFiles("Bad", "bad.bin" to bytes)
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        val size = nativeBlobStoredSize(bytes.size.toLong()).toULong()
        // The last bytes A hands of the blob never check.
        val corrupt: (SessionMessage) -> List<SessionMessage> = { message ->
            if (message is SessionMessage.BlobData && message.from + message.bytes.size.toULong() == size) {
                listOf(message.copy(bytes = PublicBytes(ByteArray(message.bytes.size))))
            } else {
                listOf(message)
            }
        }

        /** One session, cut where [cutWhen] says so of a piece B wrote; whether B started from zero again in it. */
        fun session(cutWhen: (received: Long, restarted: Boolean) -> Boolean): Boolean =
            runBlocking(Dispatchers.Default) {
                val restarted = AtomicBoolean(false)
                val last = AtomicLong(-1)
                val counter = AtomicLong()
                val running = link(a, b, counter, writeDelayMillis = 1, tamper = corrupt)
                b.onBlobPiece = { _, _, received, _ ->
                    if (received < last.getAndSet(received)) restarted.set(true)
                    if (cutWhen(received, restarted.get())) running.link.cut()
                }
                try {
                    awaitQuiet(counter, running)
                } finally {
                    b.onBlobPiece = { _, _, _, _ -> }
                    running.link.cut()
                    running.jobs.forEach { it.cancelAndJoin() }
                }
                restarted.get()
            }
        val part = 1024L * 1024L
        // A drops the connection after a part.
        assertFalse(session { received, _ -> received >= part })
        // It comes back, finishes it with bytes that do not check: B starts from zero with it
        // once, and A drops again after the next part.
        assertTrue(session { received, restarted -> restarted && received >= part })
        // It comes back again: the resumed blob does not check again, and A is backed off.
        assertFalse(session { received, restarted -> restarted && received >= part }, "B started from zero again.")
        assertFalse(blobFile(b, id).exists())
        assertEquals("wanted" to "rule", blobRow(b, id))
    }

    @Test
    fun `an open asks a second peer inside its bound when the first gives no byte`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val bytes = Random(22).nextBytes(200_000)
        val item = a.addItemWithFiles("Files", "a.bin" to bytes)
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        b.blobsOn = false
        b.restart()
        settle(listOf(a, b, c))
        assertTrue(blobFile(c, id).exists())
        assertEquals("wanted" to "rule", blobRow(b, id))
        // A fetch by the rule waits 30 seconds for a byte; the open, 12, and its fetch 8 of them.
        b.blobsOn = true
        b.restart()
        val attachment = attachmentsOf(b, item.cipherId).single()
        runBlocking(Dispatchers.Default) {
            // A takes B's asks and never answers them.
            val asked = CompletableDeferred<Unit>()
            val counter = AtomicLong()
            val stalling = link(a, b, counter) { message ->
                if (message is SessionMessage.BlobData) {
                    asked.complete(Unit)
                    emptyList()
                } else {
                    listOf(message)
                }
            }
            val opening = async { open(b, item.cipherId, attachment, stallMillis = SILENT_OPEN_MILLIS) }
            withTimeout(10_000) { asked.await() }
            val giving = link(c, b, counter)
            try {
                val opened = opening.await()
                assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
            } finally {
                listOf(stalling, giving).forEach { running ->
                    running.link.cut()
                    running.jobs.forEach { it.cancelAndJoin() }
                }
            }
        }
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
    }

    /**
     * A is the only giver. Each data message takes half the time allowed to open the file,
     * comparable to 14.3 seconds on a 32 kbit/s link with the default 30-second timeout.
     * The fetch must wait for the data and open the file.
     *
     * The clock advances by half the bound at the start of each wait. Advance it for the
     * next piece only once B recorded the previous one. A can queue both before B reads the
     * first, which would otherwise count two waits as one. Each message still takes a third
     * of the bound in real time, long enough for two checks.
     */
    @Test
    fun `an open waits out a slow giver whose message takes half its bound`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(24).nextBytes(100_000)
        val item = a.addItemWithFiles("Files", "a.bin" to bytes)
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        b.blobsOn = false
        b.restart()
        settle(listOf(a, b))
        assertEquals("wanted" to "rule", blobRow(b, id))
        val time = SteppedTimeSource()
        b.fetchTimeSource = time
        b.blobsOn = true
        b.restart()
        val attachment = attachmentsOf(b, item.cipherId).single()
        val pieces = AtomicInteger()
        b.onBlobPiece = { _, _, received, size ->
            if (received < size) time.step(PACED_OPEN_MILLIS / 2)
        }
        val opened = runBlocking(Dispatchers.Default) {
            val counter = AtomicLong()
            val paced = link(a, b, counter) { message ->
                if (message is SessionMessage.BlobData) {
                    if (pieces.get() == 0) time.step(PACED_OPEN_MILLIS / 2)
                    Thread.sleep(PACED_OPEN_MILLIS / 3)
                    pieces.incrementAndGet()
                }
                listOf(message)
            }
            try {
                open(b, item.cipherId, attachment, stallMillis = PACED_OPEN_MILLIS)
            } finally {
                paced.link.cut()
                paced.jobs.forEach { it.cancelAndJoin() }
            }
        }
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
        assertTrue(pieces.get() > 1, "The file came in ${pieces.get()} messages.")
        assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
    }

    @Test
    fun `an open after a peer answered none asks it again`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(23).nextBytes(200_000)
        val item = a.addItemWithFiles("Files", "a.bin" to bytes)
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        // A does not have the file to give yet: it answers B's ask with "none".
        a.blobsOn = false
        a.restart()
        settle(listOf(a, b))
        runQuiet(b, a)
        assertEquals("wanted" to "rule", blobRow(b, id))
        // Now it has: an open within the back-off asks it again.
        a.blobsOn = true
        a.restart()
        val attachment = attachmentsOf(b, item.cipherId).single()
        val opened = withLink(a, b) { open(b, item.cipherId, attachment, stallMillis = 3_000) }
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
    }

    @Test
    fun `a blob listed small and then above 4 MiB is not fetched by the rule, and is fetched on demand`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(24).nextBytes(4 * 1024 * 1024 + 1)
        val item = a.addItemWithFiles("Large", "large.bin" to bytes)
        val attachment = attachmentsOf(a, item.cipherId).single()
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        // A later change of the item lists its blob with a small size, as a device that got it
        // wrong might.
        val path = "/attachments/${attachment.id}"
        a.locked { database ->
            val store = a.store()
            val key = store.blobItems(id).single()
            val value = store.listing(id)
                .flatMap { store.payloadValues(it.header.id).orEmpty() }
                .first { it.path == path }
            checkNotNull(a.testAccount).write(
                WritePlace.Collection(checkNotNull(key.collection)),
                key.item,
                a.now.toEpochMilliseconds().toULong(),
                listOf(value),
                blobs = mapOf(path to listOf(BlobRef(id, SMALL.toULong()))),
            )
            database.transaction { NativeAccountRows(database, a.store(), a.primitives).rebuild(a.now) }
        }
        a.blobsOn = false
        a.restart()
        settle(listOf(a, b))
        a.blobsOn = true
        a.restart()
        b.restart()
        // The small listing made B want it by the rule.
        assertEquals("wanted" to "rule", blobRow(b, id))
        runQuiet(a, b)
        assertFalse(blobFile(b, id).exists(), "A file above 4 MiB was fetched by the rule.")
        assertTrue(blobRow(b, id)?.second != "rule" || blobRow(b, id)?.first != "held")
        val opened = withLink(a, b) {
            open(b, item.cipherId, attachmentsOf(b, item.cipherId).single(), stallMillis = 20_000)
        }
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
        assertEquals("held" to "demand", blobRow(b, id))
    }

    /** A device with a file of 200,000 bytes, which a later change lists above 4 MiB too, and its item on others. */
    private class ListedTwice(
        val a: SyncDevice,
        val b: SyncDevice,
        val c: SyncDevice,
        val item: BitwardenCipher,
        val id: Id,
        val size: Long,
    )

    /**
     * A, with a file whose blob a later change of its item lists above 4 MiB too; C, which took
     * the blob; and B, which took the item and wants the blob by the rule at its own size.
     */
    private fun listedTwice(): ListedTwice {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val bytes = Random(25).nextBytes(200_000)
        val item = a.addItemWithFiles("Files", "a.bin" to bytes)
        val attachment = attachmentsOf(a, item.cipherId).single()
        val id = checkNotNull(nativeBlobIdOf(attachment.url))
        val size = nativeBlobStoredSize(bytes.size.toLong())
        val path = "/attachments/${attachment.id}"
        a.locked { database ->
            val store = a.store()
            val key = store.blobItems(id).single()
            val value = store.listing(id)
                .flatMap { store.payloadValues(it.header.id).orEmpty() }
                .first { it.path == path }
            checkNotNull(a.testAccount).write(
                WritePlace.Collection(checkNotNull(key.collection)),
                key.item,
                a.now.toEpochMilliseconds().toULong(),
                listOf(value),
                blobs = mapOf(path to listOf(BlobRef(id, LARGE.toULong()))),
            )
            database.transaction { NativeAccountRows(database, a.store(), a.primitives).rebuild(a.now) }
        }
        settle(listOf(a, c))
        assertEquals("held" to "rule", blobRow(c, id))
        a.blobsOn = false
        a.restart()
        settle(listOf(a, b))
        assertEquals(setOf(size, LARGE), b.locked { b.store().listedBlobSizes(id) }.map { it.toLong() }.toSet())
        b.locked { database ->
            database.nativeBlobQueries.deleteByBlobId(b.accountId, id.toByteArray())
            database.nativeBlobQueries.insert(b.accountId, id.toByteArray(), size, NativeBlobState.WANTED, "rule")
        }
        b.restart()
        return ListedTwice(a, b, c, item, id, size)
    }

    private fun blobSize(
        device: SyncDevice,
        id: Id,
    ): Long? = device.locked { database ->
        database.nativeBlobQueries.getByBlobId(device.accountId, id.toByteArray()).executeAsOneOrNull()?.size
    }

    @Test
    fun `an open that fails leaves the row by the rule at its size, and the rule fetches the blob after`() {
        val fixture = listedTwice()
        val (a, b, id) = Triple(fixture.a, fixture.b, fixture.id)
        val attachment = attachmentsOf(b, fixture.item.cipherId).single()
        // A answers every ask "none": at the row's size, then at the size above 4 MiB the open allows.
        val opened = withLink(a, b) { open(b, fixture.item.cipherId, attachment, stallMillis = OPEN_MILLIS) }
        assertIs<Either.Left<Throwable>>(opened)
        assertEquals("wanted" to "rule", blobRow(b, id))
        assertEquals(fixture.size, blobSize(b, id))
        runBlocking { b.blobs.sweep(b.accountId) }
        assertEquals("wanted" to "rule", blobRow(b, id), "The sweep let the row go.")
        // A has the blob to give now: the rule fetches it.
        a.blobsOn = true
        a.restart()
        b.restart()
        runQuiet(a, b)
        assertEquals("held" to "rule", blobRow(b, id))
        assertEquals(fixture.size, blobFile(b, id).fileSize())
    }

    @Test
    fun `an open asks a second peer at the size the first answered none to, and keeps the blob by the rule`() {
        val fixture = listedTwice()
        val (a, b, c) = Triple(fixture.a, fixture.b, fixture.c)
        val attachment = attachmentsOf(b, fixture.item.cipherId).single()
        val opened = runBlocking(Dispatchers.Default) {
            val counter = AtomicLong()
            val nones = AtomicLong()
            val refusing = link(a, b, counter) { message ->
                if (message is SessionMessage.BlobNone) nones.incrementAndGet()
                listOf(message)
            }
            val opening = async { open(b, fixture.item.cipherId, attachment, stallMillis = 20_000) }
            // A answered none at both sizes before C is there.
            withTimeout(10_000) { while (nones.get() < 2) delay(5) }
            val giving = link(c, b, counter)
            try {
                opening.await()
            } finally {
                listOf(refusing, giving).forEach { running ->
                    running.link.cut()
                    running.jobs.forEach { it.cancelAndJoin() }
                }
            }
        }
        assertIs<Either.Right<ByteArray>>(opened)
        assertEquals("held" to "rule", blobRow(b, fixture.id))
        assertEquals(fixture.size, blobSize(b, fixture.id))
    }

    /**
     * A answers each ask "none", each after three quarters of the open's bound: at the row's
     * size, then at the size above 4 MiB the open allows. That second fetch changes how far the
     * fetch got, with no byte. The open still gives up in its bound from its start. B's fetch
     * measures its wait for a byte by a clock that does not move: it never lets A go itself.
     */
    @Test
    fun `an open gives up in its bound when a fetch at another size starts with no byte`() {
        val fixture = listedTwice()
        val (a, b) = fixture.a to fixture.b
        b.fetchTimeSource = SteppedTimeSource()
        b.restart()
        val attachment = attachmentsOf(b, fixture.item.cipherId).single()
        val nones = AtomicInteger()
        var nonesInBound = 0
        val (opened, took) = runBlocking(Dispatchers.Default) {
            val counter = AtomicLong()
            val slow = link(a, b, counter) { message ->
                if (message is SessionMessage.BlobNone) {
                    nones.incrementAndGet()
                    Thread.sleep(SHIFTED_OPEN_MILLIS * 3 / 4)
                }
                listOf(message)
            }
            try {
                val started = TimeSource.Monotonic.markNow()
                val opened = open(b, fixture.item.cipherId, attachment, stallMillis = SHIFTED_OPEN_MILLIS)
                nonesInBound = nones.get()
                opened to started.elapsedNow()
            } finally {
                slow.link.cut()
                slow.jobs.forEach { it.cancelAndJoin() }
            }
        }
        assertIs<Either.Left<Throwable>>(opened)
        // A answered an ask at the other size too: that fetch started inside the bound.
        assertTrue(nonesInBound >= 2, "A answered $nonesInBound asks with none before the open ended.")
        val bound = SHIFTED_OPEN_MILLIS * 3 / 2
        assertTrue(took.inWholeMilliseconds < bound, "The open gave up after $took, not inside $bound ms.")
    }

    // ---------------------------------------------------------------- handing

    @Test
    fun `a range stops once the last payload that lists its blob is erased`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        a.blobsOn = false
        a.restart()
        // 1.5 MiB: 28 Blob data messages.
        val item = a.addItemWithFiles("Large", "a.bin" to Random(16).nextBytes(1536 * 1024))
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        settle(listOf(a, b))
        a.blobsOn = true
        a.restart()
        b.restart()

        val erased = AtomicBoolean(false)
        val sentAfter = AtomicLong()
        b.onBlobPiece = { _, _, _, _ ->
            if (erased.compareAndSet(false, true)) {
                a.locked { database ->
                    val store = NativeAccountStore(database, a.token, a.primitives)
                    store.listing(id).forEach { store.erasePayload(it.header.id, a.now) }
                }
            }
        }
        runBlocking(Dispatchers.Default) {
            val counter = AtomicLong()
            val running = link(a, b, counter, writeDelayMillis = 1) { message ->
                if (message is SessionMessage.BlobData && erased.get()) sentAfter.incrementAndGet()
                listOf(message)
            }
            awaitQuiet(counter, running)
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue(erased.get())
        // What was given to the stream before the erasure may still go: a window of frames.
        val window = WRITER_MARK_FRAMES / 2 + 1
        assertTrue(sentAfter.get() <= window, "${sentAfter.get()} messages of the blob went after the erasure.")
        assertFalse(blobFile(b, id).exists())
    }

    @Test
    fun `a peer that asks for blobs and does not read ends the session`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val ends = runBlocking(Dispatchers.Default) {
            val link = MemoryLink(counter = AtomicLong())
            // A cannot write: its peer does not read.
            val gated = GatedStream(link.b).also { it.hold() }
            // B asks for many blobs that are not there, each answered "none" at once.
            val asking = TamperingStream(link.a) { message ->
                if (message is SessionMessage.Hello) {
                    listOf(message) + List(200) {
                        SessionMessage.BlobAsk(
                            Id.of(testNativeCrypto.randomBytes(32)),
                            PublicBytes(testNativeCrypto.randomBytes(16)),
                            0uL,
                            16uL,
                        )
                    }
                } else {
                    listOf(message)
                }
            }
            val ends = java.util.concurrent.ConcurrentHashMap<String, NativeSessionEnd>()
            val onA = launch { ends[a.name] = a.sessions.run(a.accountId, b.device, gated) }
            val onB = launch { ends[b.name] = b.sessions.run(b.accountId, a.device, asking) }
            try {
                withTimeout(10_000) { onA.join() }
            } finally {
                link.cut()
                listOf(onA, onB).forEach { it.cancelAndJoin() }
            }
            ends
        }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Limit), ends[a.name])
    }

    /**
     * A stalls: from B's first blob ask on its writer takes nothing more, while it still reads
     * B's asks. Each file is one range, of more Blob data messages than A gives a writer that
     * does not drain, so each range A was asked for stays open on both sides. B lets each fetch
     * go after its bound and starts the next: it keeps at most 16 ranges open, A's own limit,
     * and the session goes on. A's replies then come, late, for fetches B let go: they free the
     * ranges, and B fetches the files it had not asked for; once its waits for A are over, the
     * rest.
     */
    @Test
    fun `a stalled giver is asked for 16 ranges at most, and its late replies free them for the next files`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val files = (1..STALLED_FILES).map { "f$it.bin" to Random(it).nextBytes(STALLED_FILE_BYTES) }
        val item = a.addItemWithFiles("Files", *files.toTypedArray())
        val ids = attachmentsOf(a, item.cipherId).map { checkNotNull(nativeBlobIdOf(it.url)) }
        a.blobsOn = false
        a.restart()
        settle(listOf(a, b))
        a.blobsOn = true
        a.restart()
        b.fetchStallMillis = STALLED_FETCH_MILLIS
        b.restart()
        assertTrue(ids.all { blobRow(b, it) == "wanted" to "rule" })
        fun held() = ids.count { blobRow(b, it) == "held" to "rule" }
        runBlocking(Dispatchers.Default) {
            val link = MemoryLink(counter = AtomicLong())
            // A writes nothing from B's first blob ask on, and reads on.
            val gate = GatedStream(link.a)
            val asked = AtomicInteger()
            val asking = TamperingStream(link.b) { message ->
                if (message is SessionMessage.BlobAsk && asked.incrementAndGet() == 1) gate.hold()
                listOf(message)
            }
            val ends = java.util.concurrent.ConcurrentHashMap<String, NativeSessionEnd>()
            val onA = launch { ends[a.name] = a.sessions.run(a.accountId, b.device, gate) }
            val onB = launch { ends[b.name] = b.sessions.run(b.accountId, a.device, asking) }
            try {
                withTimeout(30_000) { while (asked.get() < BLOB_ASKS_LIMIT && ends.isEmpty()) delay(10) }
                // Many more bounds of a fetch pass: B asks for no more while 16 ranges are open.
                delay(STALLED_FETCH_MILLIS * 10)
                assertEquals(BLOB_ASKS_LIMIT, asked.get(), "Asks open beyond the giver's limit.")
                assertEquals(emptyMap(), ends.toMap(), "A session ended.")
                assertEquals(0, held())
                // A's replies come, late: their last bytes free the ranges, and B asks for more. Its
                // fetches still let A go after their bound while A drains: once its waits for A are
                // over, it asks for those again.
                gate.release()
                withTimeout(120_000) {
                    while (held() < STALLED_FILES) {
                        delay(500)
                        b.now += 61.minutes
                        b.sessions.changed(b.accountId)
                    }
                }
                assertTrue(asked.get() > BLOB_ASKS_LIMIT, "No ask went after the replies.")
                assertEquals(emptyMap(), ends.toMap(), "A session ended.")
            } finally {
                link.cut()
                listOf(onA, onB).forEach { it.cancelAndJoin() }
            }
        }
        ids.forEach { id -> assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes())) }
    }

    @Test
    fun `a blob is not handed to a device that is no longer active`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val item = a.addItemWithFiles("Files", "a.bin" to Random(6).nextBytes(1_000))
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        // C takes the item while A hands no blob, then A removes C.
        a.blobsOn = false
        a.restart()
        settle(listOf(a, c))
        assertEquals("wanted" to "rule", blobRow(c, id))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(c.device) })
        a.blobsOn = true
        a.restart()

        val ends = runBlocking(Dispatchers.Default) {
            val counter = AtomicLong()
            val running = link(a, c, counter)
            awaitQuiet(counter, running)
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
            running.ends
        }
        assertEquals(NativeSessionEnd.Closed(CloseWhy.Removed), ends[a.name])
        assertFalse(blobFile(c, id).exists())
        assertEquals("wanted" to "rule", blobRow(c, id))
        // An active device gets it.
        settle(listOf(a, b))
        assertEquals("held" to "rule", blobRow(b, id))
    }

    // ---------------------------------------------------------------- saving

    @Test
    fun `an item whose file is on the other device only is edited there, and a new file needs its blob`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        b.blobsOn = false
        b.restart()
        val item = a.addItemWithFiles(
            "Files",
            "one.txt" to Random(7).nextBytes(100),
            "two.txt" to Random(8).nextBytes(200),
        )
        settle(listOf(a, b))
        val (one, two) = attachmentsOf(b, item.cipherId)
        assertFalse(blobFile(b, checkNotNull(nativeBlobIdOf(one.url))).exists())

        // Renamed, and the other removed, by a save on B.
        val before = checkNotNull(b.cipher(item.cipherId)).data_
        val after = before.copy(attachments = listOf(one.copy(fileName = "renamed.txt")))
        b.saved(NativeChange.Rows(before, after, setOf("/attachments")))
        // A new attachment still needs its blob here.
        val current = checkNotNull(b.cipher(item.cipherId)).data_
        val stranger = BitwardenCipher.Attachment.Remote(
            id = newCipherId(),
            url = "kgblob:" + "ab".repeat(32),
            fileName = "new.txt",
            keyBase64 = Base64.encode(ByteArray(32)),
            size = 10,
        )
        val withStranger = current.copy(attachments = current.attachments + stranger)
        val refused = b.save(NativeChange.Rows(current, withStranger, setOf("/attachments")))
        assertEquals(NativeRefusal.FileNotSealed, assertIs<NativeSaveAnswer.Refused>(refused).reason)
        // So does a new element that names the blob and size of one that is there, and that
        // element with another key: neither is the element a held payload has.
        val renamed = current.attachments.map { assertIs<BitwardenCipher.Attachment.Remote>(it) }.single()
        val otherKey = Base64.encode(ByteArray(32) { 1 })
        listOf(
            current.attachments + renamed.copy(id = newCipherId(), keyBase64 = otherKey),
            current.attachments + renamed.copy(id = newCipherId()),
            listOf(renamed.copy(keyBase64 = otherKey)),
        ).forEach { attachments ->
            val after = current.copy(attachments = attachments)
            val answer = b.save(NativeChange.Rows(current, after, setOf("/attachments")))
            assertEquals(NativeRefusal.FileNotSealed, assertIs<NativeSaveAnswer.Refused>(answer).reason)
        }
        // A copy seals each file again: it does not wait for one that is elsewhere.
        assertFailsWith<NativeCopyFileElsewhereException> {
            val key = Base64.decode(checkNotNull(one.keyBase64))
            runBlocking { b.blobs.reseal(b.accountId, checkNotNull(nativeBlobIdOf(one.url)), key) }
        }

        b.blobsOn = true
        b.restart()
        settle(listOf(a, b))
        assertSynced(a, b)
        val onA = attachmentsOf(a, item.cipherId)
        assertEquals(listOf("renamed.txt"), onA.map { it.fileName })
        assertEquals(one.url, onA.single().url)
        assertTrue(two.id !in onA.map { it.id })
    }

    // ---------------------------------------------------------------- erasing

    @Test
    fun `an attachment removed and erased by the clock goes on both devices`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        // The file in an entry of its own: the item's first entry sets more than it.
        val item = noteRow("Files")
        a.saved(NativeChange.NewItem(item))
        val sealed = runBlocking { a.blobs.seal(a.accountId, Buffer().apply { write(Random(9).nextBytes(300)) }) }
        val withFile = BitwardenCipher.Attachment.Remote(
            id = newCipherId(),
            url = sealed.url,
            fileName = "a.bin",
            keyBase64 = sealed.keyBase64,
            size = sealed.fileSize,
        )
        val empty = checkNotNull(a.cipher(item.cipherId)).data_
        a.saved(NativeChange.Rows(empty, empty.copy(attachments = listOf(withFile)), setOf("/attachments")))
        a.blobs.release(listOf(sealed))
        settle(listOf(a, b))
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        assertTrue(blobFile(b, id).exists())

        val before = checkNotNull(a.cipher(item.cipherId)).data_
        a.saved(NativeChange.Rows(before, before.copy(attachments = emptyList()), setOf("/attachments")))
        settle(listOf(a, b))
        val removedAt = maxOf(a.now, b.now)
        listOf(a, b).forEach { device ->
            device.syncAt(removedAt + 1.hours)
            assertTrue(blobFile(device, id).exists(), "$device keeps it before its payload is erased.")
            device.syncAt(removedAt + 29.days + 23.hours)
            device.syncAt(removedAt + 30.days + 1.minutes)
            assertFalse(blobFile(device, id).exists(), "$device: the blob goes.")
            assertNull(blobRow(device, id))
        }
    }

    // ---------------------------------------------------------------- fairness

    @Test
    fun `a writer draining one frame at a time alternates file and slice turns only when there is room`() {
        val (a, b, id) = pairWithFile(size = 900_000)
        a.sliceRows = 1
        a.restart()

        runBlocking {
            val counter = AtomicLong()
            val link = MemoryLink(counter = counter)
            val sent = mutableListOf<String>()
            val gate = GatedStream(
                TamperingStream(link.a) { message ->
                    if (message is SessionMessage.BlobData) sent += "file"
                    if (message is SessionMessage.BundlePart && message.bundle.entries.isNotEmpty()) sent += "row"
                    listOf(message)
                },
            )
            var stepping = false
            var written = 0
            val giving = object : ByteStream by gate {
                override suspend fun write(bytes: ByteArray) {
                    gate.write(bytes)
                    written++
                    if (stepping) gate.hold()
                }
            }
            val asking = TamperingStream(link.b) { message ->
                if (message is SessionMessage.BlobAsk) {
                    stepping = true
                    gate.hold()
                }
                listOf(message)
            }
            val running = RunningLink(a, b, link)
            running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, giving) }
            running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, asking) }
            fun backlog() = checkNotNull(a.sessions.backlog(a.accountId, b.device)).first
            val turns = mutableListOf<Long>()
            var made = 0
            try {
                withTimeout(10_000) {
                    while (!gate.waiting.value) delay(1)
                    // While the writer is blocked on one two-frame message, a new open
                    // must not have to wait for a queue of already encoded file data.
                    assertTrue(backlog() <= 2, "Queued ${backlog()} file frames")
                    a.beforeSliceTurn = { turns += backlog() }
                    a.beforeSend = { made++ }
                    a.saved(*Array(8) { NativeChange.NewItem(noteRow("Row $it")) })
                    // The new ends join the blocked file. Every step frees exactly one frame.
                    while (backlog() <= 2) delay(1)
                    repeat(12) {
                        val before = written
                        gate.release()
                        while (written == before || !gate.waiting.value) delay(1)
                    }
                    assertTrue(made >= 3, "The file starved the pending slices.")
                    stepping = false
                    gate.release()
                    awaitQuiet(counter, running)
                }
                running.awaitOpenAndSettled()
                assertFairTurns(made, turns, sent)
                assertEquals(id, b.primitives.wholeBlobId(blobFile(b, id).readBytes()))
                assertSynced(a, b)
            } finally {
                link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
    }

    private fun assertFairTurns(
        made: Int,
        turns: List<Long>,
        sent: List<String>,
    ) {
        assertEquals(made, turns.size, "Only real slice turns should notify the observer: $turns")
        assertTrue(turns.all { it < WRITER_MARK_FRAMES }, "Slice notified with a full writer: $turns")
        val mixed = sent.dropWhile { it == "file" }.take(12)
        assertEquals(List(12) { if (it % 2 == 0) "row" else "file" }, mixed)
    }

    @Test
    fun `a change to an item arrives while a blob of 5 MiB is under way`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val bytes = Random(10).nextBytes(5 * 1024 * 1024)
        val item = a.addItemWithFiles("Large", "large.bin" to bytes)
        val other = noteRow("Other")
        a.saved(NativeChange.NewItem(other))
        settle(listOf(a, b))
        val attachment = attachmentsOf(b, item.cipherId).single()
        val size = nativeBlobStoredSize(bytes.size.toLong())

        val received = AtomicLong()
        val started = CompletableDeferred<Unit>()
        b.onBlobPiece = { _, _, got, _ ->
            received.set(got)
            if (got >= 1024 * 1024) started.complete(Unit)
        }
        val (opened, atChange) = runBlocking(Dispatchers.Default) {
            val counter = AtomicLong()
            val running = link(a, b, counter, writeDelayMillis = 1)
            val opening = async { open(b, item.cipherId, attachment, stallMillis = 30_000) }
            withTimeout(60_000) { started.await() }
            a.saved(NativeChange.Parts(other.cipherId, listOf(NativePartChange.Set("/name", text("Changed")))))
            val atChange = withTimeout(60_000) {
                while (b.locked { nameOf(it, other.cipherId) } != "Changed") delay(5)
                received.get()
            }
            val opened = opening.await()
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
            opened to atChange
        }
        assertTrue(atChange < size, "The change came at $atChange of $size bytes.")
        assertContentEquals(bytes, assertIs<Either.Right<ByteArray>>(opened).value)
    }

    // ---------------------------------------------------------------- helpers

    private fun nameOf(
        database: com.artemchep.keyguard.data.Database,
        cipherId: String,
    ): String? = database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()?.data_?.name

    /** A device with a file of [size] bytes, and a second device that took the item, not the blob. */
    private fun pairWithFile(size: Int = 200_000): Triple<SyncDevice, SyncDevice, Id> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val item = a.addItemWithFiles("Files", "a.bin" to Random(11).nextBytes(size))
        val id = checkNotNull(nativeBlobIdOf(attachmentsOf(a, item.cipherId).single().url))
        a.blobsOn = false
        a.restart()
        settle(listOf(a, b))
        a.blobsOn = true
        a.restart()
        b.restart()
        assertEquals("wanted" to "rule", blobRow(b, id))
        return Triple(a, b, id)
    }

    /** Runs a session between [a] and [b] where what [a] sends goes through [tamper], until no frame moves. */
    private fun runTampered(
        a: SyncDevice,
        b: SyncDevice,
        tamper: (SessionMessage) -> List<SessionMessage>,
    ): Map<String, NativeSessionEnd> = runBlocking(Dispatchers.Default) {
        val counter = AtomicLong()
        val running = link(a, b, counter, tamper = tamper)
        awaitQuiet(counter, running)
        running.link.cut()
        running.jobs.forEach { it.cancelAndJoin() }
        HashMap(running.ends)
    }

    /** [b] keeps no blob, and what came of it is a part of [a]'s blob before the bytes that ended it. */
    private fun assertNothingKept(
        a: SyncDevice,
        b: SyncDevice,
        id: Id,
    ) {
        assertFalse(blobFile(b, id).exists(), "Nothing of it is kept.")
        assertEquals("wanted" to "rule", blobRow(b, id))
        val blob = blobFile(a, id).readBytes()
        sealingFiles(b).forEach { partial ->
            val came = partial.readBytes()
            assertTrue(came.size < blob.size)
            assertContentEquals(blob.copyOf(came.size), came, "Only bytes that were asked, as they were sent.")
        }
    }

    private fun <T> withLink(
        a: SyncDevice,
        b: SyncDevice,
        block: suspend CoroutineScope.() -> T,
    ): T = runBlocking(Dispatchers.Default) {
        val counter = AtomicLong()
        val running = link(a, b, counter)
        try {
            block()
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    /** Opens [attachment] of [cipherId] on [device] as a download does, fetching its blob where it is not here. */
    private fun open(
        device: SyncDevice,
        cipherId: String,
        attachment: BitwardenCipher.Attachment.Remote,
        stallMillis: Long = 2_000,
    ): Either<Throwable, ByteArray> = runBlocking {
        val onDemand = NativeBlobOnDemand(device.sessions, stallMillis = stallMillis)
        testNativeAttachmentStore(device.manager, device.blobs, onDemand).openAsDownload(cipherId, attachment)
    }

    private fun attachmentsOf(
        device: SyncDevice,
        cipherId: String,
    ): List<BitwardenCipher.Attachment.Remote> = assertNotNull(device.cipher(cipherId)).data_.attachments
        .map { assertIs<BitwardenCipher.Attachment.Remote>(it) }

    private fun blobFile(
        device: SyncDevice,
        id: Id,
    ): Path = runBlocking {
        Path.of(device.blobs.blobDirectory(device.accountId).path.toKotlinxIoPath().toString(), id.toString())
    }

    private fun sealingFiles(device: SyncDevice): List<Path> = runBlocking {
        val directory = Path.of(device.blobs.sealingDirectory(device.accountId).path.toKotlinxIoPath().toString())
        if (directory.exists()) directory.listDirectoryEntries() else emptyList()
    }

    /** When [id]'s row on [device] says the blob was last used. */
    private fun usedAt(
        device: SyncDevice,
        id: Id,
    ): Long? = device.locked { database ->
        database.nativeBlobQueries.getByBlobId(device.accountId, id.toByteArray()).executeAsOneOrNull()?.usedAt
    }

    /** Runs one session between [a] and [b] until both settled and no frame moves, and cuts it. */
    private fun runQuiet(
        a: SyncDevice,
        b: SyncDevice,
    ) = runBlocking(Dispatchers.Default) {
        val counter = AtomicLong()
        val running = link(a, b, counter)
        awaitQuiet(counter, running)
        running.link.cut()
        running.jobs.forEach { it.cancelAndJoin() }
    }

    private fun sealingDirectory(device: SyncDevice): Path = runBlocking {
        Path.of(device.blobs.sealingDirectory(device.accountId).path.toKotlinxIoPath().toString())
    }

    /** The state of [id]'s row on [device], and why it is kept; null where it has none. */
    private fun blobRow(
        device: SyncDevice,
        id: Id,
    ): Pair<String, String>? = device.locked { database ->
        database.nativeBlobQueries.getByBlobId(device.accountId, id.toByteArray()).executeAsOneOrNull()
            ?.let { it.state to it.keptBy }
    }

    /** A clock that moves only when a test steps it, read from any thread. */
    private class SteppedTimeSource : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
        private val millis = AtomicLong()

        override fun read(): Long = millis.get()

        fun step(by: Long) {
            millis.addAndGet(by)
        }
    }

    private companion object {
        /** A size a payload lists for a blob that is far larger. */
        const val SMALL = 1_000L

        /** A size above 4 MiB that a payload lists for a blob that is far smaller. */
        val LARGE = nativeBlobStoredSize(5L * 1024L * 1024L)

        /** How long an open that gets no byte waits. */
        const val OPEN_MILLIS = 2_000L

        /** How long an open waits whose giver answers each ask "none" after three quarters of it. */
        const val SHIFTED_OPEN_MILLIS = 4_000L

        /** How long an open whose first giver is silent waits: its fetch lets that giver go after 8 s. */
        const val SILENT_OPEN_MILLIS = 12_000L

        /**
         * How long an open of a slow giver waits between two of its messages, twice what one
         * takes. A third of it is the real time each message waits: the fetch looks at its wait
         * every sixth.
         */
        const val PACED_OPEN_MILLIS = 6_000L

        /** Files of one range each, more than the 16 ranges a giver keeps open. */
        const val STALLED_FILES = 20

        /** More Blob data messages than a giver hands a stream that does not drain: a range of it stays open. */
        const val STALLED_FILE_BYTES = 300_000

        /** How long a fetch of a giver that stalls waits for a byte. */
        const val STALLED_FETCH_MILLIS = 200L

        /** Seals each of [files] on this device and saves a new item that lists them. */
        fun SyncDevice.addItemWithFiles(
            name: String,
            vararg files: Pair<String, ByteArray>,
        ): BitwardenCipher {
            val sealed: List<NativeSealedBlob> = files.map { (_, bytes) ->
                runBlocking { blobs.seal(accountId, Buffer().apply { write(bytes) }) }
            }
            val row = noteRow(name).copy(
                attachments = files.zip(sealed).map { (file, blob) ->
                    BitwardenCipher.Attachment.Remote(
                        id = newCipherId(),
                        url = blob.url,
                        fileName = file.first,
                        keyBase64 = blob.keyBase64,
                        size = blob.fileSize,
                    )
                },
            )
            saved(NativeChange.NewItem(row))
            blobs.release(sealed)
            sealed.forEach { it.fileKey.fill(0) }
            return row
        }

        /** The sync of this device's account at [at], with no peers: its pass by the clock and its sweep. */
        fun SyncDevice.syncAt(at: Instant) = runBlocking {
            SyncByNativeAccountTokenImpl(
                db = manager,
                crypto = testNativeCrypto,
                clock = object : Clock {
                    override fun now(): Instant = at
                },
                blobs = blobs,
            )(token).bind()
        }
    }
}
