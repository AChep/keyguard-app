package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareSuite
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.provider.keyguard.transport.NoiseByteStream
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuite
import com.artemchep.keyguard.provider.keyguard.transport.RelayCodec
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayPace
import com.artemchep.keyguard.provider.keyguard.transport.RelayServerFrame
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TokenBucket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlin.time.TimeSource

/** A new socket per scan. A lost peer always needs another scan. */
internal class PhoneShareChannel(
    private val dialer: RelayDialer,
    private val crypto: CryptoGenerator,
) {
    suspend fun connect(
        invite: ShareInvite,
        use: suspend (SharePeer, String) -> Unit,
    ) {
        val room = crypto.hmacSha256(invite.secret, invite.profile.roomLabel.encodeToByteArray()).toHexString()
        val error = dialer.dial { wire ->
            val inner = withTimeout(NEGOTIATE_MS) { join(wire, room) }
            check(NoiseSuite.XX_HFS_PSK3.id.toInt() == ShareSuite.ID)
            val keys = NativeCryptoNoise.generateKeyPair()
            val stream = try {
                NoiseByteStream.handshake(
                    stream = inner,
                    suite = NoiseSuite.XX_HFS_PSK3,
                    initiator = true,
                    localPrivateKey = keys.privateKey,
                    psk = invite.secret,
                    pinnedRemoteStatic = invite.receiver,
                    prologue = invite.prologue(room),
                )
            } finally {
                keys.privateKey.fill(0)
                invite.secret.fill(0)
            }
            try {
                val digits = withTimeout(NEGOTIATE_MS) { code(stream, keys.publicKey, invite.profile) }
                val peer = SharePeer(stream)
                peer.run(invite.profile) { use(peer, digits) }
            } finally {
                stream.close()
            }
            null
        }
        check(error == null)
    }

    private suspend fun code(
        stream: NoiseByteStream,
        publicKey: ByteArray,
        profile: ShareProfile,
    ): String {
        val purpose = when (profile) {
            ShareProfile.Fill -> BrowserPairingCode.Purpose.SHARE
            ShareProfile.Web -> BrowserPairingCode.Purpose.WEB
        }
        val commit = checkNotNull(stream.read())
        val nonce = crypto.seed()
        stream.write(nonce)
        val reveal = checkNotNull(stream.read())
        check(BrowserPairingCode.matches(commit, reveal, crypto, purpose))
        return BrowserPairingCode.code(
            stream.handshakeHash,
            publicKey,
            stream.remoteStatic,
            nonce,
            reveal,
            crypto,
            purpose,
        )
    }

    private suspend fun join(
        wire: RelayWire,
        room: String,
    ): ByteStream {
        suspend fun control() = RelayCodec.decodeText((wire.incoming.receive() as Frame.Text).readText())
        val welcome = control() as RelayServerFrame.Welcome
        check(welcome.version == RelayCodec.VERSION && RelayCodec.FEATURE_ROOM_FORWARD in welcome.features)
        check(welcome.limits.maxMessageBytes >= ShareInvite.RECORD_BYTES + RelayCodec.FORWARD_HEADER_SIZE)
        val started = TimeSource.Monotonic.markNow()
        val pace = TokenBucket(RelayPace.of(welcome.limits)) { started.elapsedNow().inWholeMilliseconds }
        wire.send(Frame.Text(RelayCodec.join(room)))
        val joined = control() as RelayServerFrame.Joined
        check(joined.room == room)
        val peer = joined.peers.single()
        return object : ByteStream {
            override suspend fun read(): ByteArray {
                // Including presence changes, all control frames now terminate the channel.
                val binary = wire.incoming.receive() as Frame.Binary
                val frame = checkNotNull(RelayCodec.decodeBinary(binary.data))
                check(frame.room == room && frame.from == peer && frame.payload.size <= ShareInvite.RECORD_BYTES)
                return frame.payload
            }

            override suspend fun write(bytes: ByteArray) {
                require(bytes.size <= ShareInvite.RECORD_BYTES)
                pace.acquire(bytes.size + RelayCodec.FORWARD_HEADER_SIZE)
                wire.send(Frame.Binary(true, RelayCodec.forward(room, peer, bytes)))
            }

            override suspend fun awaitWritable() = Unit

            override suspend fun close() = Unit // KtorRelayDialer owns the socket.
        }
    }

    private companion object {
        const val NEGOTIATE_MS = 20_000L
    }
}
