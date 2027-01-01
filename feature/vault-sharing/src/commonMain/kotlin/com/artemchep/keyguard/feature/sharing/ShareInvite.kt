package com.artemchep.keyguard.feature.sharing

import kotlin.io.encoding.Base64

/** An invitation has exactly one purpose. Both profiles use the built-in relay. */
enum class ShareProfile(
    val prefix: String,
    val roomLabel: String,
    val purpose: String,
) {
    Fill("B1", "keyguard-share-room/v1", "browser-fill"),
    Web("W1", "keyguard-web-room/v1", "web-item"),
}

/** The suite is fixed by this invitation format. No fallback after a failed handshake. */
object ShareSuite {
    const val ID = 4
}

class ShareInvite private constructor(
    val profile: ShareProfile,
    val expires: Long,
    val receiver: ByteArray,
    val secret: ByteArray,
    private val extensions: String,
) {
    fun encode(): String =
        "KGS1:${profile.prefix}:$expires:${Base64.encode(receiver)}:${Base64.encode(secret)}$extensions"

    fun prologue(room: String): ByteArray =
        "keyguard-share/${profile.purpose}/v1/${ShareSuite.ID}/phone-initiator/$expires/$room$extensions"
            .encodeToByteArray()

    companion object {
        const val SETUP_MS = 120_000L
        const val RECORD_BYTES = 16_384
        private const val KEY_BYTES = 32
        private const val MAX_EXTENSION_BYTES = 256
        private const val MAX_ENCODED_BYTES = 344
        private const val HEADER_BYTES = 3
        private const val EXTENSION_GROUP = 4
        private const val CRITICAL = 128
        private const val KEY = "([A-Za-z0-9+/]{43}=)"
        private val pattern = Regex("([1-9][0-9]{12}):$KEY:$KEY(:[A-Za-z0-9+/=]{1,$MAX_ENCODED_BYTES})?")

        /** A fresh invitation, issued only after the receiver has joined its empty room. */
        fun web(
            now: Long,
            receiver: ByteArray,
            secret: ByteArray,
        ): ShareInvite {
            require(receiver.size == KEY_BYTES && receiver.any { it != 0.toByte() })
            require(secret.size == KEY_BYTES && secret.any { it != 0.toByte() })
            return ShareInvite(ShareProfile.Web, now + SETUP_MS, receiver, secret, "")
        }

        fun parse(
            text: String,
            now: Long,
            expected: ShareProfile = ShareProfile.Fill,
        ): ShareInvite {
            val prefix = "KGS1:${expected.prefix}:"
            require(text.startsWith(prefix))
            val match = requireNotNull(pattern.matchEntire(text.removePrefix(prefix)))
            val (expiry, receiver, secret) = match.destructured
            val extensions = match.groupValues[EXTENSION_GROUP]
            val expires = expiry.toLong()
            require(expires - now in 1..SETUP_MS)
            if (extensions.isNotEmpty()) validateExtensions(extensions.drop(1))
            return ShareInvite(expected, expires, decode(receiver), decode(secret), extensions)
        }

        // One canonical list of u8 type, u16 big-endian length, value. No critical types defined yet.
        private fun validateExtensions(text: String) {
            val data = Base64.decode(text)
            require(data.size in 1..MAX_EXTENSION_BYTES && Base64.encode(data) == text)
            var index = 0
            var previous = 0
            while (index < data.size) {
                require(data.size - index >= HEADER_BYTES)
                val type = data[index++].toUByte().toInt()
                require(type in (previous + 1) until CRITICAL)
                previous = type
                val high = data[index++].toUByte().toInt()
                val low = data[index++].toUByte().toInt()
                index += (high shl Byte.SIZE_BITS) + low
                require(index <= data.size)
            }
        }

        private fun decode(text: String): ByteArray = Base64.decode(text).also { bytes ->
            require(bytes.size == KEY_BYTES && bytes.any { it != 0.toByte() } && Base64.encode(bytes) == text)
        }
    }
}
