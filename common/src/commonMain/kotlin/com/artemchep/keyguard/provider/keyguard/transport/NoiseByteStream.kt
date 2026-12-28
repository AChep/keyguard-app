package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.common.io.closeQuietly
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.NOISE_HANDSHAKE_TIMEOUT_MS
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeCryptoErrorCode
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.nativecrypto.NativeNoiseHandshake
import com.artemchep.keyguard.nativecrypto.NativeNoisePattern
import com.artemchep.keyguard.nativecrypto.NativeNoiseTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An encrypted [ByteStream] over another one: each message is one Noise transport message.
 * Open it with [handshake]. [remoteStatic] and [handshakeHash] identify the peer and the
 * session; pairings derive their short authentication strings from them.
 *
 * Reads and writes may run at the same time; writes keep their order, as the Noise nonces
 * need. A message that fails to decrypt ends the session: reads then return `null`. A
 * stream ends itself once it has written `maxSendNonce` messages, well before the 2^63 the
 * native nonce can count to; the session then reconnects with fresh keys.
 *
 * The native calls block, so they run on [Dispatchers.IO].
 */
class NoiseByteStream private constructor(
    private val inner: ByteStream,
    private val transport: NativeNoiseTransport,
    private val maxSendNonce: Long,
    /** The suite selected at the start of this stream. */
    val suite: NoiseSuite,
    /** The peer's static public key. */
    val remoteStatic: ByteArray,
    /** The handshake hash, equal on both sides. */
    val handshakeHash: ByteArray,
) : ByteStream {
    companion object {
        /** The largest message; the stream below must carry it plus [TAG_SIZE] bytes. */
        const val MAX_MESSAGE_SIZE: Int = NativeCryptoNoise.MAX_TRANSPORT_PAYLOAD_SIZE

        /** What Noise adds to each message. */
        const val TAG_SIZE: Int = NativeCryptoNoise.MAX_MESSAGE_SIZE - NativeCryptoNoise.MAX_TRANSPORT_PAYLOAD_SIZE

        /** 2^62 messages. */
        const val MAX_SEND_NONCE: Long = 1L shl 62

        /** Both sides of every P2P handshake bind it, followed by the id of the suite. */
        private val P2P_PROLOGUE: ByteArray = "keyguard/p2p/noise/v1".encodeToByteArray()

        /**
         * Runs a [suite] handshake over [stream] and returns the encrypted stream. The
         * initiator first sends the one-byte id of the suite, and the responder takes only
         * that one, see [NoiseSuite]. Every handshake message carries an empty payload. On
         * failure, or after [timeoutMs], closes [stream] and throws.
         *
         * @param remotePublicKey the peer's static key, required for [NoiseSuite.KK_HFS].
         * @param psk the pre-shared key, required for [NoiseSuite.XX_PSK3] and [NoiseSuite.XX_HFS_PSK3].
         *   [NoiseSuite.XX] takes neither key: it checks the peer with [pinnedRemoteStatic].
         * @param pinnedRemoteStatic the static key the peer must have, such as the one of a
         *   pairing code: checked as soon as the peer sends its key. An initiator checks it
         *   before it sends its own, so a responder with another key never learns it.
         * @param prologue what both sides bind into the handshake. P2P sync leaves it out
         *   for the P2P prologue followed by the id of the [suite]. [NoiseSuite.XX] requires
         *   the prologue of its protocol, so a forgotten one fails rather than binds the
         *   P2P one.
         * @param maxSendNonce how many messages the stream writes before it ends.
         * @throws TransportException when the stream ends or the time runs out, or a message
         * carries a payload; [NoiseSuiteException] when the initiator names another suite;
         * [NoisePinException] when the peer's key is not the pinned one; or
         * `NativeCryptoException` when the peer is not who it should be.
         */
        @Suppress("LongParameterList") // One argument per handshake input.
        suspend fun handshake(
            stream: ByteStream,
            suite: NoiseSuite,
            initiator: Boolean,
            localPrivateKey: ByteArray,
            remotePublicKey: ByteArray? = null,
            psk: ByteArray? = null,
            pinnedRemoteStatic: ByteArray? = null,
            prologue: ByteArray? = null,
            timeoutMs: Long = NOISE_HANDSHAKE_TIMEOUT_MS,
            maxSendNonce: Long = MAX_SEND_NONCE,
        ): NoiseByteStream = establish(stream, initiator, pinnedRemoteStatic, timeoutMs, maxSendNonce) {
            val boundPrologue = prologue ?: p2pPrologue(suite)
            agreeOnSuite(stream, suite, initiator)
            open(suite, initiator, localPrivateKey, remotePublicKey, psk, boundPrologue)
        }

        /**
         * [select] validates the initiator's first frame and supplies its suite and bound prologue.
         * The accepted suites take neither a remote key nor a PSK.
         */
        suspend fun accept(
            stream: ByteStream,
            localPrivateKey: ByteArray,
            timeoutMs: Long,
            select: (ByteArray) -> Pair<NoiseSuite, ByteArray>,
        ): NoiseByteStream = establish(stream, false, null, timeoutMs, MAX_SEND_NONCE) {
            val frame = stream.read() ?: throw TransportException("The stream closed during the handshake")
            val (suite, prologue) = select(frame)
            open(suite, false, localPrivateKey, null, null, prologue)
        }

        /** Native account sessions require the expected peer key even when dispatching on the suite byte. */
        internal suspend fun nativeSession(
            stream: ByteStream,
            initiator: Boolean,
            localPrivateKey: ByteArray,
            remotePublicKey: ByteArray,
            select: (Int?) -> Pair<NoiseSuite, ByteArray>,
        ): NoiseByteStream = establish(stream, initiator, null, NOISE_HANDSHAKE_TIMEOUT_MS, MAX_SEND_NONCE) {
            val named = if (initiator) null else readSuiteId(stream).toUByte().toInt()
            val (suite, prologue) = select(named)
            if (initiator) {
                stream.write(byteArrayOf(suite.id))
            } else if (suite.id.toUByte().toInt() != named) {
                throw NoiseSuiteException()
            }
            open(suite, initiator, localPrivateKey, remotePublicKey, null, prologue)
        }

        private suspend fun establish(
            stream: ByteStream,
            initiator: Boolean,
            pinnedRemoteStatic: ByteArray?,
            timeoutMs: Long,
            maxSendNonce: Long,
            start: suspend () -> NativeNoiseHandshake,
        ): NoiseByteStream {
            // Kept outside of each `withContext`, which drops its result if the caller is
            // cancelled meanwhile, so a native handle is closed unless it reaches the caller.
            var handshake: NativeNoiseHandshake? = null
            var result: NoiseByteStream? = null
            var returned = false
            try {
                withTimeoutOrNull(timeoutMs) {
                    withContext(Dispatchers.IO) {
                        handshake = start()
                    }
                    val opened = checkNotNull(handshake)
                    exchange(stream, opened, initiator, pinnedRemoteStatic)
                    withContext(Dispatchers.IO) {
                        result = finish(stream, opened, maxSendNonce)
                    }
                }
                val opened = result ?: throw TransportException("The Noise handshake timed out")
                returned = true
                return opened
            } finally {
                // One non-cancellable block: a dispatcher switch back to a cancelled caller
                // would throw, and skip the rest.
                withContext(NonCancellable) {
                    // Closing the handshake after it turned into the transport does nothing.
                    handshake?.let { withContext(Dispatchers.IO) { it.close() } }
                    if (!returned) {
                        val opened = result
                        if (opened != null) opened.close() else stream.close()
                    }
                }
            }
        }

        /** The prologue of a P2P [suite]; [NoiseSuite.XX] binds the one of its protocol. */
        private fun p2pPrologue(suite: NoiseSuite): ByteArray {
            require(suite != NoiseSuite.XX && suite != NoiseSuite.XX_HFS) { "XX binds the prologue of its protocol" }
            return P2P_PROLOGUE + suite.id
        }

        /**
         * The initiator names the [suite]; the responder reads the name and takes only that
         * suite. A changed name gets past this, but not past a handshake whose prologue
         * binds it, as the P2P one does.
         */
        private suspend fun agreeOnSuite(stream: ByteStream, suite: NoiseSuite, initiator: Boolean) {
            if (initiator) {
                stream.write(byteArrayOf(suite.id))
                return
            }
            if (readSuiteId(stream) != suite.id) throw NoiseSuiteException()
        }

        private suspend fun readSuiteId(stream: ByteStream): Byte {
            val named = stream.read() ?: throw TransportException("The stream closed during the handshake")
            return named.singleOrNull() ?: throw NoiseSuiteException()
        }

        @Suppress("LongParameterList") // One argument per handshake input.
        private fun open(
            suite: NoiseSuite,
            initiator: Boolean,
            localPrivateKey: ByteArray,
            remotePublicKey: ByteArray?,
            psk: ByteArray?,
            prologue: ByteArray,
        ): NativeNoiseHandshake = when (suite.pattern) {
            NativeNoisePattern.XX_PSK3 -> NativeCrypto.noise.xxPsk3(
                initiator = initiator,
                localPrivateKey = localPrivateKey,
                psk = requireNotNull(psk) { "XXpsk3 needs a pre-shared key" },
                prologue = prologue,
            )

            NativeNoisePattern.XX_HFS_PSK3 -> NativeCrypto.noise.xxHfsPsk3(
                initiator = initiator,
                localPrivateKey = localPrivateKey,
                psk = requireNotNull(psk) { "XXhfs+psk3 needs a pre-shared key" },
                prologue = prologue,
            )

            NativeNoisePattern.KK_HFS -> NativeCrypto.noise.kkHfs(
                initiator = initiator,
                localPrivateKey = localPrivateKey,
                remotePublicKey = requireNotNull(remotePublicKey) { "KKhfs needs the peer's static key" },
                prologue = prologue,
            )

            NativeNoisePattern.XX_HFS -> {
                require(remotePublicKey == null && psk == null)
                NativeCrypto.noise.xxHfs(initiator, localPrivateKey, prologue)
            }

            NativeNoisePattern.XX -> {
                // A key passed here would be ignored, not pinned.
                require(remotePublicKey == null && psk == null) { "XX pins the peer's key with pinnedRemoteStatic" }
                NativeCrypto.noise.xx(
                    initiator = initiator,
                    localPrivateKey = localPrivateKey,
                    prologue = prologue,
                )
            }
        }

        /** Writes and reads the handshake messages until the [handshake] is finished. */
        private suspend fun exchange(
            stream: ByteStream,
            handshake: NativeNoiseHandshake,
            initiator: Boolean,
            pinnedRemoteStatic: ByteArray?,
        ) {
            var writes = initiator
            while (!withContext(Dispatchers.IO) { handshake.isFinished() }) {
                if (writes) {
                    stream.write(withContext(Dispatchers.IO) { handshake.writeMessage() })
                } else {
                    val message = stream.read() ?: throw TransportException("The stream closed during the handshake")
                    val (payload, remote) = withContext(Dispatchers.IO) {
                        handshake.readMessage(message) to handshake.remoteStaticKey()
                    }
                    checkReceived(payload, remote, pinnedRemoteStatic)
                }
                writes = !writes
            }
        }

        /** Turns the finished [handshake] into the encrypted stream over [stream]. */
        private fun finish(
            stream: ByteStream,
            handshake: NativeNoiseHandshake,
            maxSendNonce: Long,
        ): NoiseByteStream {
            val suite = NoiseSuite.entries.first { it.pattern == handshake.pattern }
            // Read both before the handshake turns into the transport.
            val remoteStatic = checkNotNull(handshake.remoteStaticKey()) { "Noise finished without a static key" }
            val handshakeHash = handshake.handshakeHash()
            return NoiseByteStream(stream, handshake.intoTransport(), maxSendNonce, suite, remoteStatic, handshakeHash)
        }
        /**
         * Checks a received handshake message: every Keyguard handshake message is empty, as
         * a payload would only give a peer bytes to vary the handshake hash with, and the
         * peer's static key, once sent, must be the [pinned] one.
         */
        private fun checkReceived(payload: ByteArray, remote: ByteArray?, pinned: ByteArray?) {
            if (payload.isNotEmpty()) throw TransportException("A handshake message carried a payload")
            if (pinned != null && remote != null && !remote.contentEquals(pinned)) throw NoisePinException()
        }
    }

    private val readLock = Mutex()
    private val writeLock = Mutex()

    override suspend fun read(): ByteArray? = readLock.withLock {
        val message = inner.read() ?: return@withLock null
        // A failed decrypt ends the Noise session, so it ends the stream too, also where the
        // connection fails to close: the Noise session is let go all the same.
        decryptOrNull(message) ?: run {
            closeQuietly { close() }
            null
        }
    }

    override suspend fun write(bytes: ByteArray) {
        require(bytes.size <= MAX_MESSAGE_SIZE) { "A message is at most $MAX_MESSAGE_SIZE bytes" }
        writeLock.withLock {
            val message = withContext(Dispatchers.IO) { encrypt(bytes) }
            inner.write(message)
        }
    }

    override suspend fun awaitWritable() {
        inner.awaitWritable()
    }

    override suspend fun close() {
        withContext(NonCancellable) {
            try {
                inner.close()
            } finally {
                // Released even if the connection fails to close, which still reaches the caller.
                withContext(Dispatchers.IO) { transport.close() }
            }
        }
    }

    private fun encrypt(bytes: ByteArray): ByteArray {
        if (transport.sendNonce() >= maxSendNonce) {
            transport.close()
            // The session wrote its last message.
            throw NativeCryptoException(
                operation = "noise_transport_write",
                code = NativeCryptoErrorCode.INVALID_SESSION,
            )
        }
        return transport.writeMessage(bytes)
    }

    private suspend fun decryptOrNull(message: ByteArray): ByteArray? = withContext(Dispatchers.IO) {
        try {
            transport.readMessage(message)
        } catch (expected: NativeCryptoException) {
            null
        }
    }
}

/** The peer of a handshake sent another static key than the pinned one. */
class NoisePinException : Exception("The peer's static key is not the pinned one")

/**
 * Each suite has a one-byte [id]. P2P binds the ID in the prologue. Browser upgrades
 * bind the entire selection frame, including the ID and both offers. Each protocol
 * independently limits which of these suites it accepts.
 */
enum class NoiseSuite(
    val id: Byte,
    val pattern: NativeNoisePattern,
) {
    /** P2P pairing: `Noise_XXpsk3_25519_ChaChaPoly_SHA256`. */
    XX_PSK3(id = 1, pattern = NativeNoisePattern.XX_PSK3),

    /** P2P sessions: `Noise_KKhfs_25519+Kyber1024_ChaChaPoly_SHA256`, with ML-KEM-1024. */
    KK_HFS(id = 2, pattern = NativeNoisePattern.KK_HFS),

    /**
     * The browser extension's pairings and sessions: `Noise_XX_25519_ChaChaPoly_SHA256`,
     * with the prologue of `browserExtension/protocol/README.md`.
     */
    XX(id = 3, pattern = NativeNoisePattern.XX),

    /** Hybrid browser suite, with the browser v2 prologue. */
    XX_HFS(id = 5, pattern = NativeNoisePattern.XX_HFS),

    /**
     * The pairings of native accounts: `Noise_XXhfs+psk3_25519+Kyber1024_ChaChaPoly_SHA256`,
     * [XX_PSK3] with ML-KEM-1024 (native accounts format, choice F34).
     */
    XX_HFS_PSK3(id = 4, pattern = NativeNoisePattern.XX_HFS_PSK3),
}

/** The initiator of a handshake named another suite than the one the responder takes. */
class NoiseSuiteException : Exception("The peer named another Noise suite")
