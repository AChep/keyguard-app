package com.artemchep.keyguard.provider.bitwarden.crypto

import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.nativecrypto.NativeBitwardenContentFormat
import kotlin.jvm.JvmName

/**
 * Encrypts or decrypts the secret members of a model one by one. A model
 * walks its members once, and the implementation decides the direction:
 * [FieldEncryptor] or [FieldDecryptor].
 */
interface FieldCrypto {
    fun transformString(value: String): String

    /**
     * Transforms binary data that is kept as base64. [contentFormat] says what
     * the data is: a COSE cipher-text of account encryption v2 names it, and
     * must name the same when it is decrypted.
     */
    fun transformBase64(
        value: String,
        contentFormat: NativeBitwardenContentFormat = NativeBitwardenContentFormat.OCTET_STREAM,
    ): String
}

@JvmName("transformStringNullable")
fun FieldCrypto.transformString(
    value: String?,
): String? = value?.let { transformString(it) }

/**
 * Transforms a symmetric key in its encoded form, see [BitwardenSymmetricKey].
 * A key is kept as its encoded bytes, see [BitwardenSymmetricKey]. A key
 * wrapped by a key of account encryption v2 travels as its 64 raw bytes or as
 * an unpadded COSE key; the native core converts both from and to the encoded
 * form, so the stored key never changes its shape.
 */
fun FieldCrypto.transformKey(
    value: String,
): String = transformBase64(
    value = value,
    contentFormat = NativeBitwardenContentFormat.SYMMETRIC_KEY,
)

/** Encrypts the members of a model with [key]. */
class FieldEncryptor(
    private val codec: EncStringCodec,
    private val key: BitwardenSymmetricKey,
) : FieldCrypto {
    private val base64Service: Base64Service get() = codec.base64Service

    override fun transformString(value: String): String = codec.seal(
        plainText = value.encodeToByteArray(),
        key = key,
        contentFormat = NativeBitwardenContentFormat.UTF8,
    )

    override fun transformBase64(
        value: String,
        contentFormat: NativeBitwardenContentFormat,
    ): String = codec.seal(
        plainText = base64Service.decode(value),
        key = key,
        contentFormat = contentFormat,
    )
}

/** Decrypts the members of a model with [key]. */
class FieldDecryptor(
    private val codec: EncStringCodec,
    private val key: BitwardenSymmetricKey,
) : FieldCrypto {
    private val base64Service: Base64Service get() = codec.base64Service

    override fun transformString(value: String): String {
        // This should never happen, but just in case to not
        // fail the decryption process we fall back to an empty string.
        if (value.isEmpty()) {
            return value
        }
        return codec
            .open(value, key, NativeBitwardenContentFormat.UTF8)
            .decodeToString()
    }

    override fun transformBase64(
        value: String,
        contentFormat: NativeBitwardenContentFormat,
    ): String {
        val data = codec.open(value, key, contentFormat)
        return base64Service.encodeToString(data)
    }
}
