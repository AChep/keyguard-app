package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareProtocol
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.provider.keyguard.transport.NoiseByteStream
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuite
import com.artemchep.keyguard.provider.keyguard.transport.RelayCodec
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayServerFrame
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock

/** What the phone says about a transfer that the user stops, over a real connection. */
class WebShareStopTest {
    @Test
    fun stoppingBeforeTheReleaseIsCanceled() = stop(released = false)

    @Test
    fun stoppingAfterTheReleaseIsNotReportedAsCanceled() = stop(released = true)

    private fun stop(released: Boolean) = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val item = fixture.login("work")
        val vault = with(checkNotNull(fixture.vaultAccess.dependencies())) {
            WebShareVault(
                getProfiles,
                getCiphers,
                getCollections,
                PrepareAttachmentContent { _, _ -> error("No files") },
            )
        }
        val relay = TestRelay()
        val receiver = SilentReceiver(TestRelayWire(relay), fixture.crypto)
        val receiving = scope.launch { receiver.run() }
        val channel = PhoneShareChannel(TestRelayWire(relay), fixture.crypto)
        val owner = WebShare(scope, item.id, fixture.shareSession(), channel, vault)
        try {
            withTimeout(60_000) {
                receiver.joined.await()
                owner.await(WebStage.SELECT).submit(indices = listOf(0))
                owner.await(WebStage.SCAN).submit(receiver.invite)
                owner.await(WebStage.CONFIRM).submit()
                val review = owner.await(WebStage.REVIEW)
                if (released) {
                    review.submit()
                    receiver.released.await()
                }
                withContext(Dispatchers.Main) { owner.cancel() }
                val expected = if (released) WebStage.UNCERTAIN else WebStage.CANCELED
                assertEquals(expected, owner.state.value.stage)
            }
        } finally {
            withContext(Dispatchers.Main) { owner.cancel() }
            receiving.cancel()
        }
    }
}

/** A receiving browser that takes the transfer and never acknowledges a byte of it. */
private class SilentReceiver(
    private val dialer: RelayDialer,
    private val crypto: CryptoGenerator,
) {
    private val keys = NativeCryptoNoise.generateKeyPair()
    private val secret = crypto.seed()
    private val expires = Clock.System.now().toEpochMilliseconds() + 100_000

    /** The text of the QR code. */
    val invite = "KGS1:${ShareProfile.Web.prefix}:$expires:${Base64.encode(keys.publicKey)}:${Base64.encode(secret)}"

    /** Completes once the phone may join: it expects to find the browser in the room. */
    val joined = CompletableDeferred<Unit>()

    /** Completes once the phone started to send the item. */
    val released = CompletableDeferred<Unit>()

    suspend fun run() {
        dialer.dial { wire ->
            val room = crypto.hmacSha256(secret, ShareProfile.Web.roomLabel.encodeToByteArray()).toHexString()
            val now = Clock.System.now().toEpochMilliseconds()
            val stream = NoiseByteStream.handshake(
                stream = join(wire, room),
                suite = NoiseSuite.XX_HFS_PSK3,
                initiator = false,
                localPrivateKey = keys.privateKey,
                psk = secret,
                prologue = ShareInvite.parse(invite, now, ShareProfile.Web).prologue(room),
            )
            val nonce = crypto.seed()
            stream.write(BrowserPairingCode.commit(nonce, crypto, BrowserPairingCode.Purpose.WEB))
            stream.read()
            stream.write(nonce)
            val hello = ShareMessage.Hello(ShareProfile.Web.prefix, 1, 1, emptyList(), WebLimits.local)
            stream.write(ShareProtocol.encode(hello))
            stream.write(ShareProtocol.encode(ShareMessage.Verified))
            while (true) {
                val bytes = stream.read() ?: break
                // The binary parts of the item follow the start of the transfer.
                if (!released.isCompleted && ShareProtocol.decode(bytes) is ShareMessage.TransferStart) {
                    released.complete(Unit)
                }
            }
            null
        }
    }

    private suspend fun join(
        wire: RelayWire,
        room: String,
    ): ByteStream {
        suspend fun control() = RelayCodec.decodeText((wire.incoming.receive() as Frame.Text).readText())
        assertIs<RelayServerFrame.Welcome>(control())
        wire.send(Frame.Text(RelayCodec.join(room)))
        assertIs<RelayServerFrame.Joined>(control())
        joined.complete(Unit)
        val phone = assertIs<RelayServerFrame.Presence>(control()).peer
        return object : ByteStream {
            // The phone leaves with a text frame.
            override suspend fun read(): ByteArray? = (wire.incoming.receiveCatching().getOrNull() as? Frame.Binary)
                ?.let { RelayCodec.decodeBinary(it.data)?.payload }

            override suspend fun write(bytes: ByteArray) =
                wire.send(Frame.Binary(true, RelayCodec.forward(room, phone, bytes)))

            override suspend fun awaitWritable() = Unit

            override suspend fun close() = Unit
        }
    }
}

private suspend fun WebShare.await(stage: WebStage) = state.first {
    assertTrue(!it.finished || it.stage == stage, "Ended at ${it.stage}, waiting for $stage")
    it.stage == stage
}
