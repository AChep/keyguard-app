package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** Rates are decimal kbit/s. Upload goes from A to B, download from B to A. */
internal data class NetworkProfile(
    val name: String,
    val downloadKbps: Int,
    val uploadKbps: Int,
    val rttMs: Long,
    val jitterMs: Long = 0,
    val bufferFrames: Int = 8,
) {
    init {
        require(downloadKbps > 0 && uploadKbps > 0 && bufferFrames > 0)
        require(rttMs >= 0 && jitterMs >= 0)
    }

    companion object {
        val healthy = NetworkProfile("healthy", 50_000, 20_000, 20)
        val mobile = NetworkProfile("mobile", 512, 128, 300, 60)
        val poor = NetworkProfile("poor", 128, 32, 800, 200)
        val edge = NetworkProfile("edge", 32, 16, 1_500, 400)
        val asymmetric = NetworkProfile("asymmetric", 10_000, 16, 200)
        val constrained = listOf(mobile, poor, edge, asymmetric)
        val intermittent = NetworkProfile("intermittent", 1_000, 1_000, 200)
    }
}

/** Stop one direction after [afterFrames] writes. A null duration lasts until the connection dies. */
internal data class Stall(
    val afterFrames: Int,
    val durationMs: Long? = null,
)

/** No frame contents or account identifiers in diagnostics. */
internal data class Delivery(
    val fromA: Boolean,
    val type: Int,
    val size: Int,
    val atMs: Long,
)

/**
 * One connection on a single coroutine test scheduler. Each direction serializes independently.
 * Propagation overlaps subsequent writes. Jitter may bunch frames together but cannot reorder them.
 * At a cut, even a write accepted by the transport can disappear before the peer reads it.
 */
internal class SimulatedNetwork(
    private val profile: NetworkProfile,
    seed: Int,
    private val nowMs: () -> Long,
    private val cutAfter: Int? = null,
    uploadStall: Stall? = null,
    downloadStall: Stall? = null,
) {
    private val opened = nowMs()
    private val disconnected = CompletableDeferred<Unit>()
    private val up = Pipe(true, profile.uploadKbps, Random(seed), uploadStall)
    private val down = Pipe(false, profile.downloadKbps, Random(seed.inv()), downloadStall)
    val a: ByteStream = End(up, down)
    val b: ByteStream = End(down, up)
    val trace = mutableListOf<Delivery>()
    val empty get() = up.pending.value == 0 && down.pending.value == 0
    val closed get() = disconnected.isCompleted
    val peakQueued get() = maxOf(up.peakQueued, down.peakQueued)
    val uploadBytes get() = up.sentBytes
    val downloadBytes get() = down.sentBytes

    init {
        if (cutAfter == 0) cut()
    }

    fun cut() {
        if (!disconnected.complete(Unit)) return
        up.close()
        down.close()
    }

    private class Transit(
        val bytes: ByteArray,
        val atMs: Long,
    )

    private inner class Pipe(
        private val fromA: Boolean,
        private val kbps: Int,
        private val random: Random,
        private val stall: Stall?,
    ) {
        private val frames = Channel<Transit>(profile.bufferFrames)
        val pending = MutableStateFlow(0)
        var peakQueued = 0
        var sentBytes = 0L
        private var writes = 0
        private var freeUs = 0L
        private var arrivalMs = 0L
        private var silent = false

        suspend fun writable() {
            pending.first { it < profile.bufferFrames || closed }
        }

        suspend fun write(bytes: ByteArray) {
            writable()
            check(!closed) { "Connection closed" }
            if (stall != null && writes == stall.afterFrames) {
                if (stall.durationMs == null) {
                    silent = true
                } else {
                    freeUs = maxOf(freeUs, nowMs() * 1000) + stall.durationMs * 1000
                }
            }
            // Count bytes accepted by write, including buffered frames lost on disconnect.
            sentBytes += bytes.size
            writes++
            freeUs = maxOf(freeUs, nowMs() * 1000) + (bytes.size * 8_000L + kbps - 1) / kbps
            val jitter = if (profile.jitterMs == 0L) 0 else random.nextLong(-profile.jitterMs, profile.jitterMs + 1)
            val wireMs = (freeUs + 999) / 1000 + maxOf(0L, profile.rttMs / 2 + jitter)
            arrivalMs = maxOf(arrivalMs, wireMs)
            pending.value++
            peakQueued = maxOf(peakQueued, pending.value)
            check(frames.trySend(Transit(bytes, if (silent) Long.MAX_VALUE else arrivalMs)).isSuccess)
        }

        suspend fun read(): ByteArray? {
            val frame = frames.receiveCatching().getOrNull() ?: return null
            if (frame.atMs == Long.MAX_VALUE) {
                disconnected.await()
            } else {
                withTimeoutOrNull(frame.atMs - nowMs()) { disconnected.await() }
            }
            return if (closed) {
                null
            } else {
                pending.value--
                val bytes = frame.bytes
                trace += Delivery(fromA, bytes.first().toInt(), bytes.size, nowMs() - opened)
                if (trace.size == cutAfter) cut()
                bytes
            }
        }

        fun close() {
            pending.value = 0
            frames.close()
        }
    }

    private inner class End(
        private val send: Pipe,
        private val receive: Pipe,
    ) : ByteStream {
        override suspend fun read(): ByteArray? = receive.read()
        override suspend fun write(bytes: ByteArray) = send.write(bytes)
        override suspend fun awaitWritable() = send.writable()
        override suspend fun close() = cut()
    }
}
