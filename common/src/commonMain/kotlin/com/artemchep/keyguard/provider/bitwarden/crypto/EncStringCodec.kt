package com.artemchep.keyguard.provider.bitwarden.crypto

import com.artemchep.keyguard.common.exception.DecodeException
import com.artemchep.keyguard.common.service.crypto.AsymmetricCryptoKey
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.SymmetricCryptoKey2
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import kotlinx.coroutines.CancellationException

/** A COSE cipher-text of account encryption v2 is `7.` and one base64 part. */
private const val COSE_PREFIX = "7."

/** The base64 part of a COSE cipher-text, or `null` for a cipher-text of another type. */
internal fun String.coseEncrypt0Base64OrNull(): String? =
    if (startsWith(COSE_PREFIX)) substring(COSE_PREFIX.length) else null

/**
 * Opens and seals the EncStrings of a Bitwarden account.
 *
 * The key decides what a value is sealed as: a COSE key of account encryption
 * v2 seals a type 7 COSE message, which names and authenticates its content
 * format, and an AES-CBC-HMAC key seals a type 2 value, which has no content
 * format. A value is opened by its own type.
 */
class EncStringCodec(
    private val cipherEncryptor: CipherEncryptor,
    val base64Service: Base64Service,
) {
    /**
     * Decrypts [cipherText] with [key] into what its field expects. Only a
     * key must have been sealed as one; any other value opens as its bytes,
     * whatever its content format. [privateKey] opens
     * the RSA types.
     */
    fun open(
        cipherText: String,
        key: BitwardenSymmetricKey,
        contentFormat: NativeBitwardenContentFormat,
        privateKey: AsymmetricCryptoKey? = null,
    ): ByteArray {
        val opened = runCatching {
            openAny(cipherText, key, privateKey)
        }.getOrElse { e ->
            if (e is CancellationException) {
                throw e
            }
            val type = cipherText.substringBefore('.')
                // If the cipher text for some reason doesn't have a
                // dot separated type, then take only first N symbols
                // to avoid showing the whole cipher text in the error
                // message.
                .take(8)
            val info = listOfNotNull(
                key.toString(),
                privateKey?.let { "asymmetric key is ${it.privateKey.size}b long" },
            ).joinToString()
            val msg = "Failed to decode a cipher-text with the type '$type': $info. " +
                    "${e.message}"
            throw DecodeException(msg, e)
        }
        requireKeyFormat(opened, contentFormat)
        return opened.data
    }

    /** Fails, and wipes the [opened] data, if a key was expected and it is something else. */
    private fun requireKeyFormat(
        opened: Opened,
        contentFormat: NativeBitwardenContentFormat,
    ) {
        val keyFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY
        if (contentFormat == keyFormat && opened.contentFormat.let { it != null && it != keyFormat }) {
            opened.data.fill(0)
            throw DecodeException(
                message = "The cipher-text holds ${opened.contentFormat} instead of a key.",
                exception = IllegalArgumentException("Unexpected content format"),
            )
        }
    }

    /** Encrypts [plainText] with [key], see [EncStringCodec]. */
    fun seal(
        plainText: ByteArray,
        key: BitwardenSymmetricKey,
        contentFormat: NativeBitwardenContentFormat,
    ): String = when (key) {
        is BitwardenSymmetricKey.Legacy -> cipherEncryptor.encode2(
            cipherType = CipherEncryptor.Type.AesCbc256_HmacSha256_B64,
            plainText = plainText,
            symmetricCryptoKey = SymmetricCryptoKey2(key.encoded),
        )

        is BitwardenSymmetricKey.Cose -> {
            val coseEncrypt0 = NativeCrypto.bitwarden.sealEncString(
                key = key.encoded,
                plaintext = plainText,
                contentFormat = contentFormat,
            )
            COSE_PREFIX + base64Service.encodeToString(coseEncrypt0)
        }
    }

    private class Opened(
        val data: ByteArray,
        /** What a COSE cipher-text says it holds; `null` for any other type. */
        val contentFormat: NativeBitwardenContentFormat?,
    )

    private fun openAny(
        cipherText: String,
        key: BitwardenSymmetricKey,
        privateKey: AsymmetricCryptoKey?,
    ): Opened {
        val coseEncrypt0 = cipherText.coseEncrypt0Base64OrNull()
        if (coseEncrypt0 == null) {
            val data = cipherEncryptor.decode2(
                cipher = cipherText,
                symmetricCryptoKey = SymmetricCryptoKey2(key.encoded),
                asymmetricCryptoKey = privateKey,
            ).data
            return Opened(data, contentFormat = null)
        }
        // Both kinds of keys open a COSE message: a 64-byte one opens
        // the AES-256-CBC-HMAC-SHA256 profile of it.
        val opened = NativeCrypto.bitwarden.openEncString(
            key = key.encoded,
            coseEncrypt0 = base64Service.decode(coseEncrypt0),
        )
        return Opened(opened.plaintext, opened.contentFormat)
    }
}
