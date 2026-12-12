package com.artemchep.keyguard.util.webauthn

import kotlin.uuid.Uuid

object PasskeyCredentialId {
    private const val UUID_SIZE_BYTES = Long.SIZE_BYTES * 2

    /**
     * Storage may spell a wire ID as a UUID in either case or as Base64url
     * with or without Bitwarden's `b64.` prefix.
     * [canonicalId] must be in [decode] form, as every parsed descriptor ID is.
     */
    internal fun matches(canonicalId: String, storedId: String): Boolean = canonicalId == storedId ||
        encodeOrNull(storedId)?.let(::decode) == canonicalId

    /** The wire bytes of a stored ID, or `null` if it is malformed or empty. */
    fun encodeOrNull(
        credentialId: String,
    ): ByteArray? = try {
        encode(credentialId).takeIf { it.isNotEmpty() }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun encode(
        credentialId: String,
    ): ByteArray {
        // Bitwarden prefixes Base64url IDs on Credential Exchange import.
        val uuid = Uuid.parseOrNull(credentialId)
            ?: return PasskeyBase64.decode(credentialId.removePrefix("b64."))
        return ByteArray(UUID_SIZE_BYTES)
            .also { bytes ->
                uuid.toLongs { mostSignificantBits, leastSignificantBits ->
                    bytes.writeLong(offset = 0, value = mostSignificantBits)
                    bytes.writeLong(offset = Long.SIZE_BYTES, value = leastSignificantBits)
                }
            }
    }

    fun decode(
        data: ByteArray,
    ): String {
        if (data.size == UUID_SIZE_BYTES) {
            return Uuid.fromLongs(
                data.readLong(offset = 0),
                data.readLong(offset = Long.SIZE_BYTES),
            ).toString()
        }
        return PasskeyBase64.encodeToString(data)
    }

    private fun ByteArray.writeLong(
        offset: Int,
        value: Long,
    ) {
        for (index in 0 until Long.SIZE_BYTES) {
            val shift = Long.SIZE_BITS - Byte.SIZE_BITS * (index + 1)
            this[offset + index] = (value ushr shift).toByte()
        }
    }

    private fun ByteArray.readLong(
        offset: Int,
    ): Long {
        var value = 0L
        for (index in 0 until Long.SIZE_BYTES) {
            value = (value shl Byte.SIZE_BITS) or
                this[offset + index].toUByte().toLong()
        }
        return value
    }
}
