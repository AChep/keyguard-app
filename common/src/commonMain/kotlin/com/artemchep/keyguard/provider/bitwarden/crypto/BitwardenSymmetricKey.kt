package com.artemchep.keyguard.provider.bitwarden.crypto

import com.artemchep.keyguard.nativecrypto.NativeBitwardenKeyAlgorithm
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeCryptoException

/**
 * A Bitwarden symmetric key in its encoded form, whose length tells its kind:
 * 64 bytes for AES-256-CBC-HMAC, otherwise a COSE key, which is longer. Keys
 * are stored and passed around in this form, so no key needs a separate
 * format marker.
 *
 * The kind of a key decides how it encrypts, see [EncStringCodec].
 */
sealed class BitwardenSymmetricKey {
    abstract val encoded: ByteArray

    /** An AES-CBC-HMAC key. It encrypts as type 2. */
    class Legacy internal constructor(
        override val encoded: ByteArray,
    ) : BitwardenSymmetricKey()

    /** A COSE key of account encryption v2. It encrypts as type 7. */
    class Cose internal constructor(
        override val encoded: ByteArray,
    ) : BitwardenSymmetricKey()

    companion object {
        /** Length of an AES-256-CBC-HMAC key: the encryption key, then the MAC key. */
        const val LEGACY_KEY_BYTES = 64

        fun of(encoded: ByteArray): BitwardenSymmetricKey =
            if (encoded.size > LEGACY_KEY_BYTES) Cose(encoded) else Legacy(encoded)

        /**
         * Whether [data] is the user key of a Bitwarden account: the 64 bytes of an
         * AES-256-CBC-HMAC key, or the XAES-256-GCM key of account encryption v2.
         */
        fun isUserKey(data: ByteArray): Boolean = when {
            data.size == LEGACY_KEY_BYTES -> true

            data.size > LEGACY_KEY_BYTES -> try {
                val algorithm = NativeCrypto.bitwarden.inspectKey(data).algorithm
                algorithm == NativeBitwardenKeyAlgorithm.XAES_256_GCM
            } catch (_: NativeCryptoException) {
                false
            }

            else -> false
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BitwardenSymmetricKey || this::class != other::class) return false
        return encoded.contentEquals(other.encoded)
    }

    override fun hashCode(): Int = encoded.contentHashCode()

    override fun toString(): String = "${this::class.simpleName}(${encoded.size} bytes)"
}
