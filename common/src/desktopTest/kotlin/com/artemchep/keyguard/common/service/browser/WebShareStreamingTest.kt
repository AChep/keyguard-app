package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.dragout.PreparedContent
import com.artemchep.keyguard.common.service.dragout.PreparedContentLimits
import com.artemchep.keyguard.common.service.dragout.PreparedContentReader
import com.artemchep.keyguard.common.service.dragout.PreparedContentStore
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.crypto.EncryptedChunkedSpillStorage
import com.artemchep.keyguard.crypto.TestPrivateTemporaryStorage
import com.artemchep.keyguard.feature.sharing.ShareError
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareProtocol
import com.artemchep.keyguard.feature.sharing.ShareViolation
import com.artemchep.keyguard.feature.sharing.WebAttachment
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.feature.sharing.WebTransfer
import com.artemchep.keyguard.util.io.InternalKeyguardIoApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebShareStreamingTest {
    @Test
    fun streamsFiveFilesAtTheLimitWithTheOriginalManifestAndPacketBytes() = browserTest { scope ->
        val size = 2 * 1024 * 1024
        val sources = List(5) { Source(size.toLong(), it) }
        val fixture = BrowserFixture(scope)
        fixture.withFiles(sources.map { it.content }) { metadata, files ->
            assertTrue(sources.all { it.opens == 1 && !it.reading && !it.closed })
            val descriptors = sources.mapIndexed { i, source ->
                val bytes = ByteArray(size) { source.byteAt(it) }
                val sha = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
                """{"name":"$i.bin","size":$size,"sha256":"$sha"}"""
            }
            val manifest = """{"fields":[],"files":[${descriptors.joinToString(",")}]}"""
            assertEquals(manifest, metadata.decodeToString())
            var transmitted = 0
            var acknowledged = 0
            var finished = false
            WebTransfer().send(
                metadata,
                files,
                write = { packet, ack ->
                    val ordinal = packet[0].toInt()
                    when (ordinal) {
                        0 -> {
                            assertEquals(manifest, packet.decodeToString(4))
                            transmitted += metadata.size
                        }

                        in 1..5 -> {
                            val file = sources[ordinal - 1]
                            assertTrue(file.reading)
                            assertEquals(1, sources.count { it.reading })
                            val offset = (transmitted - metadata.size) % size
                            assertEquals(offset, packet.toHexString(1, 4).toInt(16))
                            assertEquals(minOf(15 * 1024, size - offset), packet.size - 4)
                            assertTrue((4 until packet.size).all { packet[it] == file.byteAt(offset + it - 4) })
                            transmitted += packet.size - 4
                        }

                        else -> if (ack == ShareMessage.Received) {
                            assertEquals(ShareMessage.Finish, ShareProtocol.decode(packet))
                            assertTrue(sources.all { it.closed })
                            finished = true
                        } else {
                            assertEquals(ShareMessage.TransferStart(metadata.size), ShareProtocol.decode(packet))
                        }
                    }
                    if (ack is ShareMessage.Ack) {
                        assertEquals(ShareMessage.Ack(transmitted), ack)
                        acknowledged = transmitted
                    }
                },
                progress = { sent, total ->
                    assertEquals(acknowledged, sent)
                    assertEquals(metadata.size + 10 * 1024 * 1024, total)
                },
            )
            assertTrue(finished)
            assertEquals(metadata.size + WebTransfer.MAX_BYTES, acknowledged)
        }
        assertTrue(sources.all { it.opens == 2 && !it.reading && it.closed })
    }

    @Test
    fun emptyFileAfterFullBudgetHasEmptyDigestAndNoReader() = browserTest { scope ->
        val full = Source(WebTransfer.MAX_BYTES.toLong())
        val empty = Source(0)
        BrowserFixture(scope).withFiles(listOf(full.content, empty.content)) { metadata, files ->
            val sha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
            assertTrue(metadata.decodeToString().contains(""""size":0,"sha256":"$sha""""))
            WebTransfer().send(metadata, files, { packet, _ -> assertTrue(packet[0].toInt() != 2) }, { _, _ -> })
        }
        assertEquals(0, empty.opens)
        assertTrue(full.closed && empty.closed)
    }

    @Test
    fun appliesNegotiatedLimitsToActualFileAndManifestBytesBeforeRelease() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        for (limits in listOf(WebLimits.local.copy(fileBytes = 1), WebLimits.local.copy(manifestBytes = 1))) {
            val source = Source(3)
            val failure = assertFailsWith<ShareViolation> {
                fixture.withFiles(listOf(source.content), limits = limits) { _, _ -> error("Over budget") }
            }
            assertEquals(ShareError.LIMIT_EXCEEDED, failure.reason)
            assertTrue(source.closed)
        }
    }

    @Test
    fun invalidVerifiedSizesCloseAllSnapshotsBeforeRelease() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        for (size in listOf(-1L, Long.MAX_VALUE, WebTransfer.MAX_BYTES.toLong())) {
            val first = Source(1)
            val last = Source(size)
            suspend fun send() = fixture.withFiles(listOf(first.content, last.content)) { _, _ ->
                error("Invalid selection")
            }
            if (size < 0) {
                assertFailsWith<IllegalArgumentException> { send() }
            } else {
                assertEquals(ShareError.LIMIT_EXCEEDED, assertFailsWith<ShareViolation> { send() }.reason)
            }
            assertEquals(0, last.opens)
            assertTrue(first.closed && last.closed)
        }
    }

    @Test
    fun stalledWindowDoesNotReadAheadAndCancellationWipesBuffers() = browserTest { scope ->
        val current = Source(120_000)
        val next = Source(10)
        val waiting = CompletableDeferred<Unit>()
        lateinit var manifest: ByteArray
        lateinit var pending: ByteArray
        val transfer = launch {
            BrowserFixture(scope).withFiles(listOf(current.content, next.content)) { metadata, files ->
                manifest = metadata
                WebTransfer().send(
                    metadata,
                    files,
                    write = { bytes, ack ->
                        if (bytes[0].toInt() == 1 && ack != null) {
                            pending = bytes
                            waiting.complete(Unit)
                            awaitCancellation()
                        }
                    },
                    progress = { sent, _ -> assertEquals(metadata.size, sent) },
                )
            }
        }
        waiting.await()
        assertEquals(4, current.packetReads)
        assertEquals(1, next.opens)
        transfer.cancelAndJoin()
        assertEquals(4, current.packetReads)
        assertFalse(current.reading)
        assertTrue(current.closed && next.closed)
        assertTrue(pending.all { it == 0.toByte() } && manifest.all { it == 0.toByte() })
    }

    @Test
    fun revocationWhileWaitingStopsAnAlreadyOpenReader() = browserTest { scope ->
        val source = Source(100_000)
        var active = true
        assertFailsWith<IllegalStateException> {
            BrowserFixture(scope).withFiles(listOf(source.content), { check(active) }) { metadata, files ->
                WebTransfer().send(
                    metadata,
                    files,
                    write = { packet, ack ->
                        if (packet[0].toInt() == 1 && ack != null) active = false
                    },
                    progress = { _, _ -> },
                )
            }
        }
        assertEquals(4, source.packetReads)
        assertTrue(source.closed && !source.reading)
    }

    @Test
    fun shortReadOnEitherPassAbortsBeforePublishingIncompleteBytes() = browserTest { scope ->
        for (pass in 1..2) {
            val file = Source(50, shortReadPass = pass)
            val writes = mutableListOf<ShareMessage?>()
            assertFailsWith<IllegalStateException> {
                BrowserFixture(scope).withFiles(listOf(file.content)) { metadata, files ->
                    WebTransfer().send(metadata, files, { _, ack -> writes += ack }, { _, _ -> })
                }
            }
            assertEquals(if (pass == 1) 0 else 2, writes.size)
            assertTrue(file.closed && !file.reading)
            assertTrue(file.lastBuffer.all { it == 0.toByte() })
        }
    }

    @OptIn(InternalKeyguardIoApi::class)
    @Test
    fun lockOrDamagedSpillBetweenPassesPreventsAnyFileWrite() = browserTest { scope ->
        assertTrue(WebTransfer.TIMEOUT_MS < PreparedContentLimits().offerLifetimeMillis)
        for (lock in listOf(true, false)) {
            val session = Job()
            lateinit var backing: ByteArray
            val storage = TestPrivateTemporaryStorage(
                tamperOnFirstSource = { bytes ->
                    backing = bytes
                    bytes
                },
            )
            PreparedContentStore(scope, LogRepositoryBridge(emptyList())).use { store ->
                val content = store.reserve(owner = session).use { reservation ->
                    val snapshot = EncryptedChunkedSpillStorage.create(storage).use { writer ->
                        writer.sink().use { it.write(ByteArray(100)) }
                        writer.seal()
                    }
                    reservation.publish("file.bin", snapshot)
                }
                BrowserFixture(scope).withFiles(listOf(content)) { metadata, files ->
                    if (lock) {
                        session.cancel()
                        assertFalse(content.isAvailable())
                    } else {
                        backing[0] = backing[0].inc()
                    }
                    val writes = mutableListOf<ShareMessage?>()
                    val failure = assertFailsWith<Exception> {
                        WebTransfer().send(metadata, files, { _, ack -> writes += ack }, { _, _ -> })
                    }
                    assertTrue(if (lock) failure is IllegalStateException else failure is IOException)
                    assertEquals(listOf<ShareMessage?>(null, ShareMessage.Ack(metadata.size)), writes)
                }
                assertFalse(content.isAvailable())
            }
            session.cancel()
        }
    }

    private suspend fun BrowserFixture.withFiles(
        contents: List<PreparedContent>,
        checkActive: suspend () -> Unit = { currentCoroutineContext().ensureActive() },
        limits: WebLimits = WebLimits.local,
        send: suspend (ByteArray, List<WebAttachment>) -> Unit,
    ) {
        // The synced metadata is intentionally inaccurate. Only verified sizes count.
        val attachments = contents.indices.map { i ->
            DSecret.Attachment.Remote("$i", null, "remote", "$i.bin", null, 1L)
        }
        val item = login("work").copy(attachments = attachments)
        ciphers.value = listOf(item)
        var index = 0
        var remaining = limits.fileBytes.toLong()
        val prepare = PrepareAttachmentContent { request, _ ->
            assertEquals(remaining.coerceAtLeast(1L), request.maximumBytes)
            assertEquals(64 * 1024L, request.memoryLimitBytes)
            assertEquals("$index", request.attachment.attachmentId)
            contents[index++].also { remaining -= it.size }
        }
        val vault = with(checkNotNull(vaultAccess.dependencies())) {
            WebShareVault(getProfiles, getCiphers, getCollections, prepare)
        }
        val parts = WebCatalog().build(item).filter { it.file != null }
        vault.withPayload(vault.items().single(), parts, checkActive, limits, use = send)
    }

    private class Source(
        size: Long,
        private val seed: Int = 0,
        private val shortReadPass: Int = 0,
    ) {
        var opens = 0
        var packetReads = 0
        var closed = false
        var reading = false
        lateinit var lastBuffer: ByteArray

        fun byteAt(position: Int) = (position * 31 + (position ushr 8) + seed).toByte()

        val content = PreparedContent(
            name = "file.bin",
            size = size,
            onOpenReader = {
                check(!closed && !reading)
                reading = true
                opens++
                object : PreparedContentReader {
                    override fun readAt(
                        position: Long,
                        data: ByteArray,
                        startIndex: Int,
                        endIndex: Int,
                    ): Int {
                        lastBuffer = data
                        if (opens == 1) {
                            assertEquals(0, startIndex)
                            assertTrue(data.size <= 64 * 1024)
                        } else {
                            assertEquals(4, startIndex)
                            assertTrue(data.size <= 15 * 1024 + 4)
                            packetReads++
                        }
                        for (i in startIndex until endIndex) data[i] = byteAt(position.toInt() + i - startIndex)
                        return endIndex - startIndex - if (opens == shortReadPass) 1 else 0
                    }

                    override fun close() {
                        reading = false
                    }
                }
            },
            isOffered = { !closed },
            onHandoff = { error("No handoff") },
            onClose = { closed = true },
        )
    }
}
