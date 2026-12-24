package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.sharing.ShareError
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareProtocol
import com.artemchep.keyguard.feature.sharing.ShareViolation
import com.artemchep.keyguard.feature.sharing.WebLimits
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SharePeerTest {
    private val hello = ShareMessage.Hello("B1", 1, 1, emptyList())

    @Test
    fun rejectsVersionAndProfileBeforeVerification() = runTest {
        for ((offer, reason) in listOf(
            hello.copy(min = 2, version = 2) to ShareError.UNSUPPORTED_VERSION,
            hello.copy(profile = "W1", limits = WebLimits.local) to ShareError.INVALID_REQUEST,
        )) {
            val wire = Wire(offer)
            assertFailsWith<ShareViolation> {
                SharePeer(wire).run(ShareProfile.Fill) { error("Unexpected approval prompt") }
            }
            assertEquals(listOf<ShareMessage>(ShareMessage.Error(reason)), wire.outgoing)
        }
    }

    @Test
    fun answersHeartbeatsAndCancelsAnOpenPromptOnEnd() = runTest {
        val wire = Wire(hello.copy(version = 2, capabilities = listOf("future")))
        val peer = SharePeer(wire)
        var cancelled = false
        peer.run(ShareProfile.Fill) {
            assertEquals(ShareMessage.HelloAck("B1", 1, emptyList()), peer.agreement)
            wire.send(ShareMessage.Verified)
            peer.awaitVerification()
            wire.send(ShareMessage.Ping)
            wire.send(ShareMessage.End)
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        assertTrue(cancelled)
        assertEquals(listOf(peer.agreement, ShareMessage.Pong), wire.outgoing)
    }

    @Test
    fun capabilityOfferDoesNotAuthorizeARequestBeforeReady() = runTest {
        val wire = Wire(hello.copy(capabilities = listOf("fill")))
        val peer = SharePeer(wire)
        assertFailsWith<ShareViolation> {
            peer.run(ShareProfile.Fill) {
                wire.send(ShareMessage.Verified)
                peer.awaitVerification()
                wire.send(ShareMessage.Fill(1, "https://example.com/", listOf("password")))
                awaitCancellation()
            }
        }
        assertEquals(listOf(peer.agreement, ShareMessage.Error(ShareError.INVALID_REQUEST)), wire.outgoing)
    }

    @Test
    fun webRequiresTheExactCumulativeAcknowledgementAndReceipt() = runTest {
        for (reply in listOf(ShareMessage.Ack(2), ShareMessage.Received)) {
            val wire = Wire(hello.copy(profile = "W1", limits = WebLimits.local))
            val peer = SharePeer(wire)
            assertFailsWith<ShareViolation> {
                peer.run(ShareProfile.Web) {
                    wire.send(ShareMessage.Verified)
                    peer.awaitVerification()
                    wire.send(reply)
                    peer.send(ShareProtocol.encode(ShareMessage.TransferStart(3)), ShareMessage.Ack(3))
                }
            }
            assertEquals(ShareMessage.Error(ShareError.INVALID_REQUEST), wire.outgoing.last())
        }
    }

    private class Wire(offer: ShareMessage.Hello) : ByteStream {
        private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val outgoing = mutableListOf<ShareMessage>()

        init {
            send(offer)
        }

        fun send(message: ShareMessage) {
            incoming.trySend(ShareProtocol.encode(message)).getOrThrow()
        }

        override suspend fun read(): ByteArray = incoming.receive()

        override suspend fun write(bytes: ByteArray) {
            outgoing += ShareProtocol.decode(bytes)
        }

        override suspend fun awaitWritable() = Unit

        override suspend fun close() = Unit
    }
}
