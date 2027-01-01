package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.sharing.IncomingItem
import com.artemchep.keyguard.feature.sharing.ShareError
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareProtocol
import com.artemchep.keyguard.feature.sharing.ShareViolation
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.feature.sharing.WebTransfer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** One reader stays active even during code entry. Commands are only valid in their own phase. */
internal class ItemReceivePeer(
    private val stream: ByteStream,
    private val crypto: CryptoGenerator,
    private val owner: ItemReceive,
    private val heartbeatMs: Long = SHARE_HEARTBEAT_MS,
) {
    private var lastPong: TimeSource.Monotonic.ValueTimeMark? = null

    suspend fun run(digits: String) {
        try {
            write(ShareProtocol.webOffer())
            val reply = next() as? ShareMessage.HelloAck ?: invalid()
            val limits = SharePeer.validate { ShareProtocol.acceptWebAgreement(reply) }
            lastPong = TimeSource.Monotonic.markNow()
            coroutineScope {
                val finished = CompletableDeferred<Unit>()
                val heartbeat = launch { heartbeat(finished) }
                verify(digits)
                receive(limits, reply.typedFields) {
                    // Finish an in-flight write before sending the final receipt.
                    finished.complete(Unit)
                    heartbeat.join()
                }
            }
        } catch (e: ShareViolation) {
            runCatchingUnlessCancelled { write(ShareMessage.Error(e.reason)) }
            throw e
        }
    }

    private suspend fun heartbeat(finished: Deferred<Unit>) {
        while (withTimeoutOrNull(heartbeatMs) { finished.await() } == null) {
            check(checkNotNull(lastPong).elapsedNow().inWholeMilliseconds < SharePeer.IDLE_MS)
            write(ShareMessage.Ping)
        }
    }

    private suspend fun verify(digits: String) = coroutineScope {
        var verified = false
        launch {
            check(owner.awaitCode() == digits)
            owner.show(ReceiveState(ReceiveStage.CONFIRM))
            verified = true
            write(ShareMessage.Verified)
        }
        expect(ShareMessage.Ready)
        if (!verified) invalid()
        owner.show(ReceiveState(ReceiveStage.READY))
    }

    private suspend fun receive(
        limits: WebLimits,
        typedFields: Boolean,
        stopHeartbeat: suspend () -> Unit,
    ) {
        expect(ShareMessage.Preparing)
        owner.show(ReceiveState(ReceiveStage.PREPARING))
        val start = next() as? ShareMessage.TransferStart ?: invalid()
        SharePeer.validate {
            IncomingItem(start.manifestBytes, limits, crypto::hashSha256, typedFields)
        }.use { incoming ->
            if (next(incoming) != ShareMessage.Finish) invalid()
            stopHeartbeat()
            val item = SharePeer.validate { incoming.finish() }
            var delivered = false
            try {
                write(ShareMessage.Received)
                owner.deliver(item)
                delivered = true
            } finally {
                if (!delivered) item.close()
            }
        }
    }

    private suspend fun expect(expected: ShareMessage) {
        if (next() != expected) invalid()
    }

    private suspend fun next(incoming: IncomingItem? = null): ShareMessage {
        while (true) {
            val bytes = checkNotNull(withTimeout(SharePeer.IDLE_MS) { stream.read() })
            try {
                check(owner.isLive)
                if (bytes.isNotEmpty() && bytes[0].toInt() in 0..WebTransfer.MAX_FILES) {
                    chunk(incoming ?: invalid(), bytes)
                } else {
                    control(bytes)?.let { return it }
                }
            } finally {
                bytes.fill(0)
            }
        }
    }

    private fun control(bytes: ByteArray): ShareMessage? =
        when (val message = SharePeer.validate { ShareProtocol.decode(bytes) }) {
            ShareMessage.Pong -> {
                if (lastPong == null) invalid()
                lastPong = TimeSource.Monotonic.markNow()
                null
            }

            ShareMessage.End, is ShareMessage.Error -> error("Sender ended the transfer")

            else -> message
        }

    private suspend fun chunk(
        incoming: IncomingItem,
        packet: ByteArray,
    ) {
        val ack = withContext(Dispatchers.Default) { SharePeer.validate { incoming.accept(packet) } }
        if (ack != null) write(ack)
        val progress = incoming.progress
        val current = owner.state.value
        if (current.stage != ReceiveStage.RECEIVING || progress != current.progress) {
            owner.show(ReceiveState(ReceiveStage.RECEIVING, progress = progress))
        }
    }

    private suspend fun write(message: ShareMessage) {
        check(owner.isLive)
        stream.write(ShareProtocol.encode(message))
    }

    private fun invalid(): Nothing = throw ShareViolation(ShareError.INVALID_REQUEST)
}
