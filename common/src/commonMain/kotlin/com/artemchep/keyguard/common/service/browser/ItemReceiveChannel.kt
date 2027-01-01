package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareSuite
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.nativecrypto.NativeNoiseKeyPair
import com.artemchep.keyguard.provider.keyguard.transport.NoiseByteStream
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuite
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import kotlinx.coroutines.withTimeout
import kotlin.time.Clock

/** A W1 responder. It never accepts browser fill, enrolls a device or reuses a room. */
internal class ItemReceiveChannel(
    private val dialer: RelayDialer,
    private val crypto: CryptoGenerator,
) {
    suspend fun receive(owner: ItemReceive) {
        val error = dialer.dial { wire ->
            val keys = NativeCryptoNoise.generateKeyPair()
            val stream = try {
                connect(wire, owner, keys)
            } finally {
                keys.privateKey.fill(0)
            }
            try {
                val digits = withTimeout(SharePeer.IDLE_MS) { code(stream, keys.publicKey) }
                ItemReceivePeer(stream, crypto, owner).run(digits)
            } finally {
                stream.close()
            }
            null
        }
        check(error == null)
    }

    private suspend fun connect(
        wire: RelayWire,
        owner: ItemReceive,
        keys: NativeNoiseKeyPair,
    ): NoiseByteStream {
        val secret = crypto.seed()
        try {
            val room = crypto.shareRoom(secret, ShareProfile.Web)
            lateinit var invite: ShareInvite
            val inner = wire.joinShareRoom(room) {
                invite = ShareInvite.web(Clock.System.now().toEpochMilliseconds(), keys.publicKey, secret)
                owner.show(ReceiveState(ReceiveStage.SCAN, invitation = invite.encode()))
            }
            owner.show(ReceiveState(ReceiveStage.CONNECTING))
            check(NoiseSuite.XX_HFS_PSK3.id.toInt() == ShareSuite.ID)
            return NoiseByteStream.handshake(
                stream = inner,
                suite = NoiseSuite.XX_HFS_PSK3,
                initiator = false,
                localPrivateKey = keys.privateKey,
                psk = secret,
                prologue = invite.prologue(room),
            )
        } finally {
            secret.fill(0)
        }
    }

    private suspend fun code(
        stream: NoiseByteStream,
        publicKey: ByteArray,
    ): String {
        val purpose = BrowserPairingCode.Purpose.WEB
        val nonce = crypto.seed()
        try {
            stream.write(BrowserPairingCode.commit(nonce, crypto, purpose))
            val phoneNonce = checkNotNull(stream.read())
            return try {
                val digits = BrowserPairingCode.code(
                    stream.handshakeHash,
                    stream.remoteStatic,
                    publicKey,
                    phoneNonce,
                    nonce,
                    crypto,
                    purpose,
                )
                stream.write(nonce)
                digits
            } finally {
                phoneNonce.fill(0)
            }
        } finally {
            nonce.fill(0)
        }
    }
}
