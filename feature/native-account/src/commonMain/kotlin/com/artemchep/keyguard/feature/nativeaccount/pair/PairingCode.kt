package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.Base32
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes

// The layout of the linked devices' pairing code,
//
//     0x4B ‖ version 1 ‖ flags ‖ secret (32) ‖ key (32) ‖ expiry (u32, seconds) ‖
//     relay (u16 length ‖ UTF-8) ‖ ice (u16 length ‖ UTF-8) ‖ extensions
//
// Each extension is `type (u8) ‖ length (u16) ‖ value`, with at most 256 bytes in total.
// In the flags, bit 0 is zero and the scope in bits 1 to 3 is 2 (native accounts).
// The writer includes the purpose (0x81), a nondefault profile if needed (0x83), then
// relay storage if off (0x02, value 0). Each value is one byte. The text form is `KGP:`
// followed by the upper-case base32 of the bytes without padding.

/**
 * What a pairing is for: the value of the code's extension 0x81. It also says which side shows
 * the code: the device that has the account, except with [Join].
 */
@Suppress("MagicNumber") // Pairing code field sizes.
enum class PairingPurpose(val code: Int) {
    /** Flow 1: add this account to a device ([AddDeviceMember], [AddDeviceJoiner]). */
    AddDevice(1),

    /** Flow 2: invite a person ([InviteShower], [InviteReader]). */
    Invite(2),

    /** Flow 3: recover with a kit ([RecoverShower], [RecoverReader]). */
    Recover(3),

    /**
     * Flow 1 with the code on the other side: the new device shows it, and a device of the
     * account reads it and adds the new device. The same machines run both.
     */
    Join(4),
    ;

    /** `true` for flow 1, whichever side shows the code. */
    internal val isAddDevice: Boolean get() = this == AddDevice || this == Join
}

/** Why bytes or text are not a code of a native account's pairing. */
enum class CodeRefusal {
    /**
     * Not a code: the first byte, a field cut short, a URL too long or not UTF-8, flags this
     * format does not set, an extension cut short.
     */
    Malformed,

    /** A code of a later version: this build needs an update. */
    NewerVersion,

    /** A code of an earlier version. */
    OlderVersion,

    /** A code of another scope: linked devices, or something this build does not know. */
    OtherScope,

    /** A code of this scope without the extension of the purpose. */
    NoPurpose,

    /** A code of this scope with that extension twice. */
    TwoPurposes,

    /** A purpose that is not 1, 2, 3 or 4, or not one byte. */
    UnknownPurpose,

    /** Another extension whose type's high bit says a reader must know it. */
    NeededExtension,
}

/** What reading a code gives. Reading never throws. */
sealed interface CodeRead {
    class Ok(val code: NativePairingCode) : CodeRead

    data class Refused(val reason: CodeRefusal) : CodeRead
}

/**
 * A pairing code of a native account.
 *
 * @property secret the one-time secret of 32 bytes, which keys the `Noise_XXhfs+psk3` handshake
 * and the digits. The caller's to wipe; it is not copied and never printed.
 * @property showerKey the X25519 half of the showing device's `sessionKey`: the one in the account,
 * or, with [PairingPurpose.Join], the one the new device made for this pairing.
 * @property expiresAt when the code expires, in seconds since 1970, four bytes.
 * @property relay the URL of the relay the two devices meet at; null for the default one. It is
 * the account's, except with [PairingPurpose.Join]: the new device does not know the account's,
 * which comes in message 1 ([PairingRelay]).
 * @property ice the ICE servers' URL, of the same relay; null for the default one.
 * @property purpose what the pairing is for.
 * @property profile the pairing profile. The original profile needs no extension.
 * @property relayStorage `false` where the showing device keeps the account's relay storage off:
 * the device that reads the code keeps it off too. With [PairingPurpose.Join] it says nothing:
 * message 1 does.
 */
class NativePairingCode(
    val secret: ByteArray,
    val showerKey: PublicBytes,
    val expiresAt: Long,
    relay: String?,
    ice: String?,
    val purpose: PairingPurpose,
    val relayStorage: Boolean = true,
    val profile: Int = PAIR_SUITE,
) {
    val relay: String? = relay?.takeIf { it.isNotEmpty() }

    val ice: String? = ice?.takeIf { it.isNotEmpty() }

    init {
        require(secret.size == KEY_SIZE && showerKey.size == KEY_SIZE) { "A code's secret and key are 32 bytes." }
        require(profile in 1..SessionProfiles.MAX_ID)
        require(expiresAt in 0..MAX_EXPIRY) { "The expiry does not fit four bytes." }
        require(urlFits(this.relay) && urlFits(this.ice)) {
            "A URL of a code is at most $MAX_URL_SIZE bytes."
        }
    }

    /** `true` once [nowMillis], milliseconds since 1970, reached the expiry. */
    fun isExpired(nowMillis: Long): Boolean = nowMillis >= expiresAt * MILLIS_PER_SECOND

    /** The bytes of the code. They hold the secret: the caller's to wipe. */
    fun toByteArray(): ByteArray {
        val relayBytes = relay?.encodeToByteArray() ?: ByteArray(0)
        val iceBytes = ice?.encodeToByteArray() ?: ByteArray(0)
        val extensions = buildList {
            add(PURPOSE_EXTENSION to purpose.code)
            if (profile != PAIR_SUITE) add(PROFILE_EXTENSION to profile)
            if (!relayStorage) add(RELAY_STORAGE_EXTENSION to RELAY_STORAGE_OFF)
        }
        val size = MIN_SIZE + relayBytes.size + iceBytes.size + extensions.size * (EXTENSION_HEAD + 1)
        val out = ByteWriter(size)
        out.number(1, MAGIC.toLong())
        out.number(1, VERSION.toLong())
        out.number(1, (SCOPE shl SCOPE_SHIFT).toLong())
        out.bytes(secret)
        out.bytes(showerKey.toByteArray())
        out.number(EXPIRY_SIZE, expiresAt)
        out.number(URL_LENGTH_SIZE, relayBytes.size.toLong())
        out.bytes(relayBytes)
        out.number(URL_LENGTH_SIZE, iceBytes.size.toLong())
        out.bytes(iceBytes)
        extensions.forEach { (type, value) ->
            out.number(1, type.toLong())
            out.number(URL_LENGTH_SIZE, 1)
            out.number(1, value.toLong())
        }
        return out.bytes
    }

    /** The text form: `KGP:` and the upper-case base32 of the bytes. It holds the secret. */
    fun toText(): String {
        val bytes = toByteArray()
        return try {
            buildString(PREFIX.length + Base32.length(bytes.size)) {
                append(PREFIX)
                Base32.write(bytes) { append(it) }
            }
        } finally {
            bytes.fill(0)
        }
    }

    override fun toString(): String =
        "NativePairingCode(purpose=$purpose, expiresAt=$expiresAt, relay=$relay, ice=$ice, relayStorage=$relayStorage)"

    companion object {
        /** The first byte of every code. */
        const val MAGIC: Int = 0x4B

        /** The code's version, the linked devices' one. */
        const val VERSION: Int = 1

        /** The scope of native accounts, in bits 1 to 3 of the flags. */
        const val SCOPE: Int = 2

        /** The extension of the purpose; its high bit says a reader must know it. */
        const val PURPOSE_EXTENSION: Int = 0x81

        /** Critical, with one profile byte. The original profile is implicit. */
        const val PROFILE_EXTENSION: Int = 0x83

        /**
         * The extension of the relay storage, written only where it is off, with the value
         * [RELAY_STORAGE_OFF]. Its high bit is clear: a build that does not know it skips it,
         * and keeps relay storage on.
         */
        const val RELAY_STORAGE_EXTENSION: Int = 0x02

        /** The value of [RELAY_STORAGE_EXTENSION] that turns relay storage off; any other leaves it on. */
        const val RELAY_STORAGE_OFF: Int = 0

        /** The prefix of the text form. */
        const val PREFIX: String = "KGP:"

        /** The largest URL of a code, in UTF-8 bytes. */
        const val MAX_URL_SIZE: Int = 1024

        /** The most bytes of extensions, their types and lengths included. */
        const val MAX_EXTENSIONS_SIZE: Int = 256

        private const val KEY_SIZE = 32
        private const val EXPIRY_SIZE = 4
        private const val URL_LENGTH_SIZE = 2
        private const val EXTENSION_HEAD = 3
        private const val MIN_SIZE = 3 + 2 * KEY_SIZE + EXPIRY_SIZE + 2 * URL_LENGTH_SIZE
        private const val MAX_EXPIRY = 0xFFFF_FFFFL
        private const val MILLIS_PER_SECOND = 1_000L
        private const val SCOPE_SHIFT = 1
        private const val SCOPE_MASK = 0b111
        private const val NEEDED = 0x80

        /** The longest text that can be a code: longer text is not decoded. */
        private val maxTextLength = PREFIX.length + Base32.length(MIN_SIZE + 2 * MAX_URL_SIZE + MAX_EXTENSIONS_SIZE)

        /** `true` where [url] is at most [MAX_URL_SIZE] bytes. */
        internal fun urlFits(url: String?): Boolean = url == null || url.encodeToByteArray().size <= MAX_URL_SIZE

        /**
         * Reads the text form of a code: the prefix and the base32 in either case, white space
         * around it skipped.
         */
        @Suppress("ReturnCount") // Each check of the text stops it.
        fun readText(text: String): CodeRead {
            val trimmed = text.trim()
            if (trimmed.length > maxTextLength || !trimmed.startsWith(PREFIX, ignoreCase = true)) {
                return CodeRead.Refused(CodeRefusal.Malformed)
            }
            val bytes = Base32.read(trimmed.length - PREFIX.length) { trimmed[PREFIX.length + it] }
                ?: return CodeRead.Refused(CodeRefusal.Malformed)
            return try {
                read(bytes)
            } finally {
                bytes.fill(0)
            }
        }

        /**
         * Reads the [bytes] of a code. After the magic and version, the reader checks
         * the layout, flags and scope, then unknown required extensions, the profile and
         * the purpose. An absent profile means [PAIR_SUITE]. A repeated or malformed
         * profile is invalid, and an unsupported profile needs a newer reader.
         * Unknown optional extensions are skipped. The secret is copied out of [bytes].
         */
        fun read(bytes: ByteArray): CodeRead = read(bytes, setOf(PAIR_SUITE))

        @Suppress("ReturnCount", "CyclomaticComplexMethod")
        internal fun read(
            bytes: ByteArray,
            supported: Set<Int>,
        ): CodeRead {
            val reader = ByteReader(bytes)
            val magic = reader.number(1)
            val version = reader.number(1)
            if (!reader.valid || magic != MAGIC.toLong()) return CodeRead.Refused(CodeRefusal.Malformed)
            if (version > VERSION) return CodeRead.Refused(CodeRefusal.NewerVersion)
            if (version < VERSION) return CodeRead.Refused(CodeRefusal.OlderVersion)
            val flags = reader.number(1).toInt()
            val secret = reader.bytes(KEY_SIZE)
            val key = reader.bytes(KEY_SIZE)
            val expiresAt = reader.number(EXPIRY_SIZE)
            val relay = reader.url()
            val ice = reader.url()
            val extensions = reader.extensions()
            val scope = (flags shr SCOPE_SHIFT) and SCOPE_MASK
            val refusal = when {
                !reader.valid || extensions == null -> CodeRefusal.Malformed

                flags and (SCOPE_MASK shl SCOPE_SHIFT).inv() != 0 -> CodeRefusal.Malformed

                scope != SCOPE -> CodeRefusal.OtherScope

                extensions.any { (type, _) ->
                    type != PURPOSE_EXTENSION && type != PROFILE_EXTENSION && type and NEEDED != 0
                } -> CodeRefusal.NeededExtension

                else -> null
            }
            val profiles = extensions.orEmpty().filter { it.first == PROFILE_EXTENSION }
            val profile = if (profiles.isEmpty()) {
                PAIR_SUITE
            } else {
                profiles.singleOrNull()?.second?.singleOrNull()?.toUByte()?.toInt()
            }
            val purposes = extensions.orEmpty().filter { (type, _) -> type == PURPOSE_EXTENSION }
            val value = purposes.singleOrNull()?.second
            val purpose = PairingPurpose.entries.firstOrNull { value?.size == 1 && it.code == value[0].toInt() }
            val answer = when {
                refusal != null -> refusal
                profile == null || profile == 0 -> CodeRefusal.Malformed
                profile !in supported -> CodeRefusal.NeededExtension
                purposes.isEmpty() -> CodeRefusal.NoPurpose
                purposes.size > 1 -> CodeRefusal.TwoPurposes
                purpose == null -> CodeRefusal.UnknownPurpose
                else -> null
            }
            if (answer != null || purpose == null || profile == null) {
                secret.fill(0)
                return CodeRead.Refused(answer ?: CodeRefusal.UnknownPurpose)
            }
            val storageOff = extensions.orEmpty().any { (type, bytes) ->
                type == RELAY_STORAGE_EXTENSION && bytes.size == 1 && bytes[0].toInt() == RELAY_STORAGE_OFF
            }
            val code = NativePairingCode(secret, PublicBytes(key), expiresAt, relay, ice, purpose, !storageOff, profile)
            return CodeRead.Ok(code)
        }
    }
}

/** Collects the bytes of a code. */
private class ByteWriter(size: Int) {
    val bytes = ByteArray(size)
    private var at = 0

    fun number(
        size: Int,
        value: Long,
    ) {
        for (index in 0 until size) {
            bytes[at++] = (value shr (BITS * (size - 1 - index))).toByte()
        }
    }

    fun bytes(value: ByteArray) {
        value.copyInto(bytes, at)
        at += value.size
    }

    private companion object {
        const val BITS = 8
    }
}

/**
 * Reads the fields of a code, one after another. A field past the end, or a URL that is too
 * long or not UTF-8, reads as zeros or null and makes the code not [valid]. Nothing is taken
 * for a length before it is checked against what is left.
 */
private class ByteReader(private val bytes: ByteArray) {
    private var at = 0

    var valid = true
        private set

    fun bytes(size: Int): ByteArray {
        if (bytes.size - at < size) {
            valid = false
            at = bytes.size
            return ByteArray(size)
        }
        return bytes.copyOfRange(at, at + size).also { at += size }
    }

    fun number(size: Int): Long {
        var value = 0L
        val raw = bytes(size)
        raw.forEach { value = (value shl BITS) or (it.toLong() and MASK) }
        return value
    }

    fun url(): String? {
        val size = number(2).toInt()
        if (size > NativePairingCode.MAX_URL_SIZE || size > bytes.size - at) {
            valid = false
            return null
        }
        val text = bytes(size).decodeUtf8OrNull()
        if (text == null) valid = false
        return text?.takeIf { it.isNotEmpty() }
    }

    /** The extensions to the end, as type and value; null where one is cut short or there are too many bytes. */
    @Suppress("ReturnCount") // Each check of an extension stops it.
    fun extensions(): List<Pair<Int, ByteArray>>? {
        if (bytes.size - at > NativePairingCode.MAX_EXTENSIONS_SIZE) return null
        val out = mutableListOf<Pair<Int, ByteArray>>()
        while (at < bytes.size && valid) {
            val type = number(1).toInt()
            val size = number(2).toInt()
            if (!valid || size > bytes.size - at) return null
            out += type to bytes(size)
        }
        return out.takeIf { valid }
    }

    private companion object {
        const val BITS = 8
        const val MASK = 0xffL
    }
}

private fun ByteArray.decodeUtf8OrNull(): String? = try {
    decodeToString(throwOnInvalidSequence = true)
} catch (expected: CharacterCodingException) {
    null
}
