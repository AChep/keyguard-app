package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserProtocolException
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSelection
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuites
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserTransport
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import com.artemchep.keyguard.provider.keyguard.transport.NoiseByteStream
import kotlin.io.encoding.Base64
import kotlinx.coroutines.withTimeoutOrNull

/** A proof of possession. Only the two pairing records can confirm the pin. */
internal class BrowserIdentity(
    val pin: String,
    val transcript: ByteArray,
    val offer: List<Int>,
    val mode: Mode,
) {
    enum class Mode(val pairingPurpose: BrowserPairingCode.Purpose) {
        NEW(BrowserPairingCode.Purpose.ENROLL),
        MIGRATING(BrowserPairingCode.Purpose.MIGRATE),
        ENROLLED(BrowserPairingCode.Purpose.MIGRATE),
    }
}

/** Three bounded encrypted records before any RPC. See protocol §2. */
internal class BrowserIdentityExchange(
    private val crypto: CryptoGenerator,
    private val selection: BrowserSelection,
    private val session: BrowserExtensionSession,
    private val appStatic: ByteArray,
) {
    suspend fun authenticate(noise: NoiseByteStream, pairings: BrowserPairings, timeout: Long): BrowserIdentity =
        withTimeoutOrNull(timeout) {
            runCatchingUnlessCancelled {
                val seed = pairings.signingKeys.seed(crypto)
                try {
                    exchange(noise, seed)
                } finally {
                    seed.fill(0)
                }
            }.getOrNull()
        } ?: throw BrowserProtocolException("Browser identity verification failed")

    private suspend fun exchange(noise: NoiseByteStream, seed: ByteArray): BrowserIdentity {
        val request = checkNotNull(noise.read())
        require(request.size - keyBytes - 1 in 1..BrowserSuites.MAX_SUITES)
        val mode = BrowserIdentity.Mode.entries[request.first().toInt()]
        val offer = request.drop(keyBytes + 1).map { it.toUByte().toInt() }
        require(BrowserSuites.validOffer(offer) && selection.suite.id in offer)
        require(selection.offer == null || selection.offer == offer)
        val extension = request.copyOfRange(1, keyBytes + 1)
        val app = identitySignature.publicKeyFromSeed(seed)
        val response = app + selection.localOffer.map { it.toByte() }.toByteArray()
        val hash = transcript(noise, request, response)
        val signature = signAppProof(seed, hash)
        noise.write(response + signature)
        val peer = checkNotNull(noise.read())
        require(verifyExtensionProof(extension, hash, peer))
        val pin = crypto.hashSha256("keyguard-browser-keys/v1\n".encodeToByteArray() + extension + app)
        return BrowserIdentity(Base64.encode(pin), hash, offer, mode)
    }

    private fun transcript(noise: NoiseByteStream, request: ByteArray, response: ByteArray): ByteArray {
        val origin = session.origin.encodeToByteArray()
        val transport: Byte = if (session.transport == BrowserTransport.WEBSOCKET) 1 else 0
        return crypto.hashSha256(
            "keyguard-browser-identity/v1\n".encodeToByteArray() +
                byteArrayOf(selection.suite.id.toByte(), 2, transport) +
                byteArrayOf((origin.size ushr Byte.SIZE_BITS).toByte(), origin.size.toByte()) +
                origin + noise.handshakeHash + noise.remoteStatic + appStatic +
                (request.size - keyBytes - 1).toByte() + request + (response.size - keyBytes).toByte() + response,
        )
    }

    companion object {
        private const val TRANSCRIPT_HASH_BYTES = 32
        private val identitySignature = NativeCryptoPrimitives.mlDsa87
        private val keyBytes = identitySignature.publicKeyBytes

        private val proofDomain = "keyguard-browser-proof/v1\n".encodeToByteArray()

        fun signAppProof(seed: ByteArray, transcript: ByteArray): ByteArray {
            require(transcript.size == TRANSCRIPT_HASH_BYTES)
            return identitySignature.sign(seed, proofDomain + byteArrayOf(0) + transcript)
        }

        fun verifyExtensionProof(publicKey: ByteArray, transcript: ByteArray, signature: ByteArray): Boolean {
            require(transcript.size == TRANSCRIPT_HASH_BYTES)
            return identitySignature.verify(publicKey, proofDomain + byteArrayOf(1) + transcript, signature)
        }
    }
}
