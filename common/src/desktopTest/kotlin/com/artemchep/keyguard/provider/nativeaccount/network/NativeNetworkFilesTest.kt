@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_RULE_FILE_MAX_BYTES
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.BLOB_DATA_BYTES
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_BLOB_STALL_MILLIS
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeNetworkFilesTest {
    @Test
    fun `an interrupted automatic download resumes from another device`() {
        for (size in listOf(100 * 1024L, 1024 * 1024L, NATIVE_RULE_FILE_MAX_BYTES)) {
            interruptedAttachment(size)
        }
    }

    @Test
    fun `an open switches giver at 20 seconds and a background download at 30 seconds`() {
        attachmentStall(100 * 1024L, switchMs = 30_000)
        attachmentStall(NATIVE_RULE_FILE_MAX_BYTES + 1, switchMs = 20_000)
    }
}

/** Real files and IO dispatchers, including cancellation during a partially written range. */
internal fun interruptedAttachment(size: Long) = withAttachment(size) { a, b, c, id ->
    val stored = nativeBlobStoredSize(size)
    if (size > NATIVE_RULE_FILE_MAX_BYTES) {
        // An explicit cancellation releases the demand. The next sweep discards an
        // abandoned partial, so opening again must ask for the first range.
        val opening = async { b.sessions.fetchOnDemand(b.accountId, id, NATIVE_BLOB_STALL_MILLIS) { _, _ -> } }
        val first = transfer(a, b, id, size, start = 0, interruptAt = 1)
        assertEquals(first, b.partialFiles().single().fileSize())
        opening.cancelAndJoin()
        b.restart()
        b.blobs.sweep(b.accountId)
        assertTrue(b.partialFiles().isEmpty())
    }

    download(b, id, size) {
        var prefix = 0L
        for (cut in listOf(1L, stored / 2, stored - BLOB_DATA_BYTES)) {
            if (cut <= prefix) continue
            prefix = transfer(a, b, id, size, start = prefix, interruptAt = cut)
            assertTrue(prefix in cut until stored, "size=$size cut=$cut prefix=$prefix")
            // Background downloads survive restarts. An open stays active across link loss.
            if (size <= NATIVE_RULE_FILE_MAX_BYTES) b.restart()
            b.blobs.sweep(b.accountId)
            assertFalse(b.blobs.isHeld(b.accountId, id))
            assertEquals(prefix, b.partialFiles().single().fileSize())
        }
        transfer(c, b, id, size, start = prefix)
    }
}

/** Hold file IO at fixed protocol times. Advance only after observing an actual write or request. */
private fun attachmentStall(
    size: Long,
    switchMs: Long,
) = withAttachment(size) { a, b, c, id ->
    val time = TestCoroutineScheduler()
    val job = Job(coroutineContext[Job])
    val scope = CoroutineScope(job + StandardTestDispatcher(time))
    val counter = AtomicLong()
    val stopped = CompletableDeferred<Unit>()
    val first = CompletableDeferred<Long>()
    suspend fun drain(until: suspend () -> Boolean) = withTimeout(15_000) {
        time.runCurrent()
        while (!until()) {
            delay(1) // Allow the real file and database dispatchers to return.
            time.runCurrent()
        }
    }
    b.fetchTimeSource = time.timeSource
    b.restart()
    b.onBlobPiece = { peer, _, _, _ ->
        assertEquals(c.device, peer)
        first.complete(time.currentTime)
    }
    try {
        val demand = if (size > NATIVE_RULE_FILE_MAX_BYTES) {
            scope.async {
                b.sessions.fetchOnDemand(b.accountId, id, NATIVE_BLOB_STALL_MILLIS) { _, _ -> }
            }
        } else {
            null
        }
        scope.link(a, b, counter) { message ->
            if (message is SessionMessage.BlobData) {
                stopped.complete(Unit)
                emptyList()
            } else {
                listOf(message)
            }
        }
        drain { stopped.isCompleted }
        scope.link(c, b, counter)
        drain { b.sessions.isSettled(b.accountId, c.device) }
        time.advanceTimeBy(switchMs - 1)
        time.runCurrent()
        assertFalse(first.isCompleted)
        time.advanceTimeBy(1)
        drain { first.isCompleted }
        assertEquals(switchMs, first.await())
        drain { b.blobs.isHeld(b.accountId, id) && demand?.isCompleted != false }
        if (demand != null) assertTrue(demand.await())
    } finally {
        job.cancel()
        drain { job.isCompleted }
    }
}

private fun withAttachment(
    size: Long,
    exercise: suspend CoroutineScope.(SyncDevice, SyncDevice, SyncDevice, Id) -> Unit,
) = realTime {
    val a = firstDevice()
    val b = pairDevice(a, "B")
    val c = pairDevice(a, "C")
    val devices = listOf(a, b, c)
    try {
        val sealed = FilePattern(size).buffered().use { a.blobs.seal(a.accountId, it) }
        try {
            a.addAttachment(sealed)
            // Exchange just the references so C can get its own copy while B is offline.
            devices.forEach {
                it.blobsOn = false
                it.restart()
            }
            settle(devices)
            devices.forEach {
                it.blobsOn = true
                it.restart()
            }
            val id = sealed.id
            download(c, id, size) { transfer(a, c, id, size, start = 0) }
            assertFalse(b.blobs.isHeld(b.accountId, id))
            exercise(a, b, c, id)
            b.restart()
            assertTrue(b.blobs.isHeld(b.accountId, id))
            assertTrue(b.partialFiles().isEmpty())
            b.assertContents(sealed)
            assertComplete(a, b, c)
        } finally {
            sealed.fileKey.fill(0)
        }
    } finally {
        devices.forEach {
            it.driver.close()
            it.blobRoot.toFile().deleteRecursively()
        }
    }
}

private fun SyncDevice.addAttachment(sealed: NativeSealedBlob) {
    val file = BitwardenCipher.Attachment.Remote(
        id = newCipherId(),
        url = sealed.url,
        fileName = "example.bin",
        keyBase64 = sealed.keyBase64,
        size = sealed.fileSize,
    )
    val note = noteRow("With attachment").copy(attachments = listOf(file))
    saved(NativeChange.NewItem(note))
    blobs.release(listOf(sealed))
}

private suspend fun SyncDevice.assertContents(sealed: NativeSealedBlob) {
    val size = sealed.fileSize
    blobs.open(accountId, sealed.id, sealed.fileKey).buffered().use { actual ->
        FilePattern(size).buffered().use { expected ->
            var offset = 0L
            while (offset < size) {
                val length = minOf(size - offset, 65_536).toInt()
                val matches = actual.readByteArray(length).contentEquals(expected.readByteArray(length))
                assertTrue(matches, "File differs at offset $offset of $size")
                offset += length
            }
            assertTrue(actual.exhausted())
        }
    }
}

private suspend fun SyncDevice.partialFiles(): List<Path> {
    val staging = blobs.sealingDirectory(accountId).path.toKotlinxIoPath()
    return Path.of(staging.toString()).listDirectoryEntries()
}

private suspend fun download(
    device: SyncDevice,
    id: Id,
    size: Long,
    block: suspend () -> Unit,
) = coroutineScope {
    val demand = if (size > NATIVE_RULE_FILE_MAX_BYTES) {
        async {
            device.sessions.fetchOnDemand(device.accountId, id, NATIVE_BLOB_STALL_MILLIS) { _, _ -> }
        }
    } else {
        null
    }
    block()
    if (demand != null) assertTrue(demand.await())
}

private suspend fun transfer(
    giver: SyncDevice,
    receiver: SyncDevice,
    id: Id,
    size: Long,
    start: Long,
    interruptAt: Long? = null,
): Long = withTimeout(60_000) {
    val firstRequest = AtomicLong(-1)
    val paused = CompletableDeferred<Long>()
    receiver.onBlobPiece = { peer, blob, received, _ ->
        assertEquals(giver.device, peer)
        assertEquals(id, blob)
        if (interruptAt != null && received >= interruptAt) {
            paused.complete(received)
            // Hold the driver here until the session is cancelled. No extra buffered frame
            // can turn a cut near the end into an uninterrupted download.
            awaitCancellation()
        }
    }
    // Observe the request on the wire. The hand-over observer only sees metadata.
    val running = link(receiver, giver, AtomicLong()) { message ->
        if (message is SessionMessage.BlobAsk && message.blob == id) {
            firstRequest.compareAndSet(-1, message.from.toLong())
        }
        listOf(message)
    }
    try {
        val result = if (interruptAt == null) {
            while (!receiver.blobs.isHeld(receiver.accountId, id)) delay(10)
            nativeBlobStoredSize(size)
        } else {
            paused.await()
        }
        assertEquals(start, firstRequest.get(), "size=$size from=$start")
        result
    } finally {
        running.link.cut()
        running.jobs.forEach { it.cancelAndJoin() }
        receiver.onBlobPiece = { _, _, _, _ -> }
    }
}

/** A repeatable source with a fixed memory footprint, independent of how the reader chunks it. */
private class FilePattern(private var left: Long) : RawSource {
    private val random = Random(77)
    private val bytes = ByteArray(64 * 1024)
    private var cursor = bytes.size

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (left == 0L) return -1
        if (cursor == bytes.size) {
            random.nextBytes(bytes)
            cursor = 0
        }
        val n = minOf(left, byteCount, (bytes.size - cursor).toLong()).toInt()
        sink.write(bytes, cursor, cursor + n)
        cursor += n
        left -= n
        return n.toLong()
    }

    override fun close() = Unit
}
