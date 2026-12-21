@file:OptIn(ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.p2psync.session.BlobExchange
import com.artemchep.keyguard.feature.p2psync.session.BlobExchangeConfig
import com.artemchep.keyguard.feature.p2psync.session.Frame
import com.artemchep.keyguard.feature.p2psync.session.FrameType
import com.artemchep.keyguard.feature.p2psync.session.MessagePadding
import com.artemchep.keyguard.feature.p2psync.session.SessionEffect
import com.artemchep.keyguard.provider.keyguard.P2pGroupBlobs
import com.artemchep.keyguard.provider.keyguard.crypto.NativeP2pCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class KeyguardPeerBlobsTest {
    /** Blobs whose reads wait for [gate], recording what was read and what the peer said it holds. */
    private class GatedBlobs : P2pGroupBlobs {
        val gate = CompletableDeferred<Unit>()
        val reads = mutableListOf<String>()
        val peerBlobs = mutableListOf<Collection<String>>()

        override val config = BlobExchangeConfig()
        override val version: StateFlow<Long> = MutableStateFlow(0L)

        override suspend fun held(): Set<String> = emptySet()

        override suspend fun read(hash: String): ByteArray {
            reads += hash
            gate.await()
            return ByteArray(1)
        }

        override fun onPeerBlobs(peerId: String, hashes: Collection<String>) {
            peerBlobs += hashes
        }

        override fun claimNext(peerId: String, resume: String?): String? = null

        override fun wanted(): Set<String> = emptySet()

        override suspend fun onReceived(peerId: String, hash: String, bytes: ByteArray) = Unit

        override fun onFailed(peerId: String, hash: String) = Unit

        override fun onSessionEnded(peerId: String) = Unit
    }

    /** One blob, handed over while [shared]. */
    private class SwitchedBlobs(
        val hash: String,
        val bytes: ByteArray,
        override val config: BlobExchangeConfig = BlobExchangeConfig(),
        private val onReceive: suspend () -> Unit = {},
    ) : P2pGroupBlobs {
        var shared = true
        var failRefresh = false
        var reads = 0
        val changes = MutableSharedFlow<Unit>()

        override val version = MutableStateFlow(0L)

        override suspend fun held(): Set<String> {
            check(!failRefresh)
            return if (shared) setOf(hash) else emptySet()
        }

        override suspend fun read(hash: String): ByteArray? {
            reads++
            return bytes.takeIf { shared && hash == this.hash }
        }

        override fun onPeerBlobs(peerId: String, hashes: Collection<String>) = Unit

        override fun claimNext(peerId: String, resume: String?): String? = null

        override fun wanted(): Set<String> = emptySet()

        override suspend fun onReceived(
            peerId: String,
            hash: String,
            bytes: ByteArray,
        ) = onReceive()

        override fun onFailed(peerId: String, hash: String) = Unit

        override fun onSessionEnded(peerId: String) = Unit
    }

    private val exchange = BlobExchange(NativeP2pCrypto(NativeCryptoGenerator()))

    private fun TestScope.startPeer(
        blobs: SwitchedBlobs,
        sent: MutableList<Frame>,
        clock: () -> Long = { testScheduler.currentTime },
    ): KeyguardPeerBlobs {
        val peer = KeyguardPeerBlobs("peer", blobs, blobs.changes, clock)
        backgroundScope.launch {
            peer.run(flowOf(true)) { block ->
                exchange.block().filterIsInstance<SessionEffect.SendFrame>().mapTo(sent) { it.frame }
            }
        }
        runCurrent()
        return peer
    }

    // A later request could evict the blob itself. Check the idle session before posting one.
    private fun KeyguardPeerBlobs.cachedBlob(): Any? =
        javaClass.getDeclaredField("served").apply { isAccessible = true }.get(this)

    @Test
    fun `the idle session releases a blob on the first wake after its window timeout`() = runTest {
        val blobs = SwitchedBlobs(
            hash = "words",
            bytes = ByteArray(4) { it.toByte() },
            config = BlobExchangeConfig(windowTimeoutMs = 10_000),
        )
        val sent = mutableListOf<Frame>()
        val peer = startPeer(blobs, sent)
        peer.post(SessionEffect.ReadBlob("words", offset = 0, maxLength = 1))
        runCurrent()
        advanceTimeBy(5_000)
        peer.post(SessionEffect.ReadBlob("words", offset = 1, maxLength = 1))
        runCurrent()
        assertEquals(1, blobs.reads)

        // The second window renewed the deadline, which falls on the 15 s wake.
        advanceTimeBy(blobs.config.windowTimeoutMs - 1)
        blobs.version.value++
        runCurrent()
        assertNotNull(peer.cachedBlob())
        advanceTimeBy(1)
        runCurrent()
        assertNull(peer.cachedBlob())

        peer.post(SessionEffect.ReadBlob("words", offset = 2, maxLength = 1))
        runCurrent()
        assertEquals(2, blobs.reads)
        assertEquals(FrameType.BLOB_DATA, sent.last().type)
        val payload = assertNotNull(MessagePadding.unpad(sent.last().payload))
        assertEquals(2.toByte(), payload.last())
    }

    @Test
    fun `a request arriving while a received blob is processed respects the outgoing deadline`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val blobs = SwitchedBlobs("words", ByteArray(4), onReceive = { gate.await() })
        val sent = mutableListOf<Frame>()
        val peer = startPeer(blobs, sent)
        peer.post(SessionEffect.ReadBlob("words", offset = 0, maxLength = 1))
        runCurrent()
        advanceTimeBy(blobs.config.windowTimeoutMs - 1)
        peer.post(SessionEffect.PublishBlob("other", byteArrayOf(1)))
        runCurrent()

        advanceTimeBy(1)
        peer.post(SessionEffect.ReadBlob("words", offset = 1, maxLength = 1))
        gate.complete(Unit)
        runCurrent()
        assertEquals(2, blobs.reads)
        assertEquals(FrameType.BLOB_DATA, sent.last().type)
    }

    @Test
    fun `a request posted after an idle clock sample gets its own expiry check`() = runTest {
        val blobs = SwitchedBlobs("words", ByteArray(4))
        val sent = mutableListOf<Frame>()
        var now = 0L
        var afterSample: (() -> Unit)? = null
        val peer = startPeer(blobs, sent) { now.also { afterSample?.invoke() } }
        peer.post(SessionEffect.ReadBlob("words", offset = 0, maxLength = 1))
        runCurrent()

        // The reader posts just as the deadline passes, after the idle check sampled the clock.
        now = blobs.config.windowTimeoutMs - 1
        afterSample = {
            afterSample = null
            now++
            peer.post(SessionEffect.ReadBlob("words", offset = 1, maxLength = 1))
        }
        blobs.version.value++
        runCurrent()
        assertEquals(2, blobs.reads)
        assertEquals(FrameType.BLOB_DATA, sent.last().type)
    }

    @Test
    fun `stopping sharing releases a partially served blob before another request`() = runTest {
        val blobs = SwitchedBlobs("words", ByteArray(4))
        val sent = mutableListOf<Frame>()
        val peer = startPeer(blobs, sent)
        peer.post(SessionEffect.ReadBlob("words", offset = 0, maxLength = 2))
        runCurrent()
        assertNotNull(peer.cachedBlob())

        blobs.shared = false
        blobs.failRefresh = true
        blobs.changes.emit(Unit)
        runCurrent()
        assertNotNull(peer.cachedBlob())
        assertEquals(FrameType.BLOB_DATA, sent.last().type)

        blobs.failRefresh = false
        blobs.changes.emit(Unit)
        runCurrent()
        assertEquals(FrameType.BLOB_HAVE, sent.last().type)
        assertNull(peer.cachedBlob())

        blobs.shared = true
        peer.post(SessionEffect.ReadBlob("words", offset = 2, maxLength = 1))
        runCurrent()
        assertEquals(FrameType.BLOB_DATA, sent.last().type)
        assertEquals(2, blobs.reads)
        assertNotNull(peer.cachedBlob())

        // Sharing changed twice between refreshes. The advertised set is still empty.
        blobs.shared = false
        blobs.version.value++
        runCurrent()
        assertNull(peer.cachedBlob())
        assertEquals(FrameType.BLOB_DATA, sent.last().type)
    }

    @Test
    fun `a blob is served only while its category is shared`() = runTest {
        val blobs = SwitchedBlobs(hash = "words", bytes = ByteArray(4) { it.toByte() })
        val sent = mutableListOf<Frame>()
        val peer = startPeer(blobs, sent)
        sent.clear()
        // A window past the end keeps nothing here.
        peer.post(SessionEffect.ReadBlob("words", offset = 5, maxLength = 1))
        runCurrent()
        peer.post(SessionEffect.ReadBlob("words", offset = 0, maxLength = 2))
        runCurrent()
        // The next window comes from the blob kept here.
        peer.post(SessionEffect.ReadBlob("words", offset = 2, maxLength = 2))
        runCurrent()
        assertEquals(listOf(FrameType.BLOB_NOPE, FrameType.BLOB_DATA, FrameType.BLOB_DATA), sent.map { it.type })
        assertEquals(2, blobs.reads)

        // The last window lets the blob go: asking for it again reads it again.
        peer.post(SessionEffect.ReadBlob("words", offset = 0, maxLength = 2))
        runCurrent()
        assertEquals(FrameType.BLOB_DATA, sent.last().type)
        assertEquals(3, blobs.reads)

        // The user stops syncing the category: the kept blob is not served either.
        blobs.shared = false
        peer.post(SessionEffect.ReadBlob("words", offset = 0, maxLength = 2))
        runCurrent()
        assertEquals(FrameType.BLOB_NOPE, sent.last().type)
    }

    @Test
    fun `a peer that asks faster than the blobs are read gets its newest window only`() = runTest {
        val blobs = GatedBlobs()
        val peer = KeyguardPeerBlobs("peer", blobs, emptyFlow(), clock = { testScheduler.currentTime })
        val job = launch { peer.run(flowOf(true)) { block -> exchange.block() } }
        runCurrent()
        // The first window holds the reader while the peer keeps asking.
        peer.post(SessionEffect.ReadBlob("first", offset = 0, maxLength = 1))
        runCurrent()
        repeat(10_000) { index ->
            peer.post(SessionEffect.ReadBlob("blob $index", offset = 0, maxLength = 1))
            peer.post(SessionEffect.PeerBlobs(listOf("held $index")))
        }
        blobs.gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("first", "blob 9999"), blobs.reads)
        assertEquals(listOf<Collection<String>>(listOf("held 9999")), blobs.peerBlobs)
        job.cancel()
    }
}
