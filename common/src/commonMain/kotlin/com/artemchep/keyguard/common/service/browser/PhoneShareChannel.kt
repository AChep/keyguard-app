package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareSuite
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.provider.keyguard.transport.NoiseByteStream
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuite
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import kotlinx.coroutines.withTimeout

/** A new socket per scan. A lost peer always needs another scan. */
internal class PhoneShareChannel(
    private val dialer: RelayDialer,
    private val crypto: CryptoGenerator,
) {
    suspend fun connect(
        invite: ShareInvite,
        use: suspend (SharePeer, String) -> Unit,
    ) {
        val room = crypto.shareRoom(invite.secret, invite.profile)
        val error = dialer.dial { wire ->
            val inner = wire.joinShareRoom(room)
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
                val digits = withTimeout(SHARE_NEGOTIATE_MS) { code(stream, keys.publicKey, invite.profile) }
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
}
