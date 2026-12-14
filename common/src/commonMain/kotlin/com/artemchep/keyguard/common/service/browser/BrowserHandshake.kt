package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityProfile
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserProtocolException
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSelection
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.provider.keyguard.transport.NoiseByteStream
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuite
import com.artemchep.keyguard.provider.keyguard.transport.NoiseSuiteException
import com.artemchep.keyguard.provider.keyguard.transport.TransportException

/** Owns the encrypted stream until the identity proof and application session have ended. */
internal class BrowserHandshake(
    private val pairings: BrowserPairings,
    private val crypto: CryptoGenerator,
    private val session: BrowserExtensionSession,
    private val timeoutMs: Long,
) {
    suspend fun open(
        stream: ByteStream,
        serve: suspend (NoiseByteStream, ByteArray, BrowserSelection, BrowserIdentity?) -> Unit,
    ) {
        val keys = pairings.appKeyPair() ?: return
        lateinit var selected: BrowserSelection
        val noise = browserHandshake(stream, keys.privateKey, timeoutMs) { frame ->
            selected = BrowserSuite.enabled.parse(frame) ?: throw NoiseSuiteException()
            val suite = selected.suite
            val native = NoiseSuite.entries.singleOrNull { it.id.toUByte().toInt() == suite.pattern }
                ?: throw NoiseSuiteException()
            native to suite.prologue(session.origin, selected.binding)
        } ?: return
        try {
            val identity = when (selected.suite.identity) {
                BrowserIdentityProfile.X25519 -> null
                BrowserIdentityProfile.X25519_ML_DSA_87 ->
                    BrowserIdentityExchange(crypto, selected, session, keys.publicKey)
                        .authenticate(noise, pairings, timeoutMs)
            }
            serve(noise, keys.publicKey, selected, identity)
        } catch (_: TransportException) {
            // The stream ended.
        } catch (_: BrowserProtocolException) {
            // The extension broke the protocol.
        } finally {
            noise.close()
        }
    }
}

/** The encrypted stream, or `null` when the handshake fails; then the stream is closed. */
private suspend fun browserHandshake(
    stream: ByteStream,
    privateKey: ByteArray,
    handshakeTimeoutMs: Long,
    select: (ByteArray) -> Pair<NoiseSuite, ByteArray>,
): NoiseByteStream? = try {
    NoiseByteStream.accept(stream, privateKey, handshakeTimeoutMs, select)
} catch (_: TransportException) {
    null
} catch (_: NoiseSuiteException) {
    // Another suite ID: the session ends without a reply.
    null
} catch (_: NativeCryptoException) {
    null
}
