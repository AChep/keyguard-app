package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.sharing.ShareError
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareProtocol
import com.artemchep.keyguard.feature.sharing.ShareViolation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One reader, including while the owner is answering a prompt. A reply must be expected
 * before its triggering write. Out-of-order commands are never buffered for a later phase.
 */
internal class SharePeer(private val stream: ByteStream) {
    private val verified = CompletableDeferred<ShareMessage>()
    private var pending: CompletableDeferred<ShareMessage>? = verified
    lateinit var agreement: ShareMessage.HelloAck
        private set

    suspend fun run(
        profile: ShareProfile,
        use: suspend () -> Unit,
    ) {
        try {
            val offer = read() as? ShareMessage.Hello ?: invalid()
            agreement = validate { ShareProtocol.negotiate(offer, profile) }
            write(agreement)
            coroutineScope {
                val reader = launch { listen() }
                try {
                    use()
                } finally {
                    reader.cancel()
                }
            }
        } catch (e: PeerEnded) {
            // A closing browser is expected for a fill. Only a receipt completes a web transfer.
            if (profile != ShareProfile.Fill) throw e
        } catch (e: ShareViolation) {
            runCatchingUnlessCancelled { write(ShareMessage.Error(e.reason)) }
            throw e
        }
    }

    suspend fun awaitVerification() {
        if (verified.await() != ShareMessage.Verified) invalid()
        pending = null
    }

    suspend fun nextFill(reply: ShareMessage): ShareMessage.Fill =
        exchange { write(reply) } as? ShareMessage.Fill ?: invalid()

    suspend fun send(
        bytes: ByteArray,
        expected: ShareMessage?,
    ) {
        if (expected == null) {
            stream.write(bytes)
        } else {
            val reply = withTimeoutOrNull(IDLE_MS) { exchange { stream.write(bytes) } }
            if (reply != expected) invalid()
        }
    }

    private suspend fun exchange(send: suspend () -> Unit): ShareMessage {
        check(pending == null)
        val next = CompletableDeferred<ShareMessage>()
        pending = next
        try {
            send()
            return next.await()
        } finally {
            pending = null
        }
    }

    suspend fun write(message: ShareMessage) {
        val bytes = ShareProtocol.encode(message)
        try {
            if (bytes.size > ShareInvite.RECORD_BYTES - TAG_BYTES) throw ShareViolation(ShareError.LIMIT_EXCEEDED)
            stream.write(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun read(): ShareMessage {
        val bytes = checkNotNull(withTimeoutOrNull(IDLE_MS) { stream.read() })
        return try {
            validate { ShareProtocol.decode(bytes) }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun listen() {
        while (true) {
            when (val message = read()) {
                ShareMessage.Ping -> write(ShareMessage.Pong)

                ShareMessage.End -> throw PeerEnded()

                is ShareMessage.Error -> error("Sharing peer ended the session")

                else -> {
                    if (pending?.complete(message) != true) invalid()
                    if (message == ShareMessage.Received) return
                }
            }
        }
    }

    private class PeerEnded : Exception()

    companion object {
        const val IDLE_MS = 30_000L
        private const val TAG_BYTES = 16

        private fun invalid(): Nothing = throw ShareViolation(ShareError.INVALID_REQUEST)

        inline fun <T> validate(block: () -> T): T = try {
            block()
        } catch (_: IllegalArgumentException) {
            invalid()
        } catch (_: NoSuchElementException) {
            invalid()
        }
    }
}
