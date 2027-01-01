package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.provider.keyguard.transport.RelayCodec
import com.artemchep.keyguard.provider.keyguard.transport.RelayPace
import com.artemchep.keyguard.provider.keyguard.transport.RelayServerFrame
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TokenBucket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.TimeSource

internal const val SHARE_HEARTBEAT_MS = 10_000L
internal const val SHARE_NEGOTIATE_MS = 20_000L

internal fun CryptoGenerator.shareRoom(
    secret: ByteArray,
    profile: ShareProfile,
) = hmacSha256(secret, profile.roomLabel.encodeToByteArray()).toHexString()

/** The scanner joins exactly one waiting peer. Only a receiver can publish an invitation in an empty room. */
internal suspend fun RelayWire.joinShareRoom(
    room: String,
    onWaiting: (() -> Unit)? = null,
): ByteStream {
    val (welcome, joined) = withTimeout(SHARE_NEGOTIATE_MS) {
        val welcome = control() as RelayServerFrame.Welcome
        check(welcome.version == RelayCodec.VERSION && RelayCodec.FEATURE_ROOM_FORWARD in welcome.features)
        check(welcome.limits.maxMessageBytes >= ShareInvite.RECORD_BYTES + RelayCodec.FORWARD_HEADER_SIZE)
        send(Frame.Text(RelayCodec.join(room)))
        welcome to (control() as RelayServerFrame.Joined)
    }
    val started = TimeSource.Monotonic.markNow()
    val pace = TokenBucket(RelayPace.of(welcome.limits)) { started.elapsedNow().inWholeMilliseconds }
    check(joined.room == room)
    val peer = if (onWaiting == null) {
        joined.peers.single()
    } else {
        check(joined.peers.isEmpty())
        onWaiting()
        waitForScanner(room)
    }
    val receiving = onWaiting != null
    return object : ByteStream {
        override suspend fun read(): ByteArray {
            var packet = incoming.receive()
            // A relay pong from the QR screen can arrive just after the scanner joins.
            while (receiving && packet.isRelayPong()) {
                packet = incoming.receive()
            }
            // Including presence changes, all other control frames terminate this single-use channel.
            val frame = checkNotNull(RelayCodec.decodeBinary((packet as Frame.Binary).data))
            check(frame.room == room && frame.from == peer && frame.payload.size <= ShareInvite.RECORD_BYTES)
            return frame.payload
        }

        override suspend fun write(bytes: ByteArray) {
            require(bytes.size <= ShareInvite.RECORD_BYTES)
            pace.acquire(bytes.size + RelayCodec.FORWARD_HEADER_SIZE)
            send(Frame.Binary(true, RelayCodec.forward(room, peer, bytes)))
        }

        override suspend fun awaitWritable() = Unit

        override suspend fun close() = Unit // KtorRelayDialer owns the socket.
    }
}

private fun Frame.isRelayPong() = this is Frame.Text && RelayCodec.decodeText(readText()) == RelayServerFrame.Pong

private suspend fun RelayWire.control() = RelayCodec.decodeText((incoming.receive() as Frame.Text).readText())

private suspend fun RelayWire.waitForScanner(room: String) = coroutineScope {
    val heartbeat = launch {
        while (true) {
            delay(SHARE_HEARTBEAT_MS)
            send(Frame.Text(RelayCodec.PING))
        }
    }
    try {
        var next = withTimeout(SharePeer.IDLE_MS) { control() }
        while (next == RelayServerFrame.Pong) next = withTimeout(SharePeer.IDLE_MS) { control() }
        check(next is RelayServerFrame.Presence && next.joined && next.room == room)
        next.peer
    } finally {
        heartbeat.cancel()
    }
}
