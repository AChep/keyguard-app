package com.artemchep.keyguard.common.service.crypto

/**
 * The codec of the `<type>.<base64 parts>` cipher strings of types 0 to 6.
 * Besides the Bitwarden provider it wraps Keyguard's own secrets, such as the
 * vault key behind a security key and the payloads of device-to-device sync.
 *
 * The type 7 of Bitwarden account encryption v2 is not one of them: a COSE
 * message needs a typed Bitwarden key, see `EncStringCodec`.
 */
interface CipherEncryptor {
    @Suppress("EnumEntryName")
    enum class Type(
        val byte: Byte,
        val type: String = byte.toString(),
    ) {
        AesCbc256_B64(byte = 0),
        AesCbc128_HmacSha256_B64(byte = 1),
        AesCbc256_HmacSha256_B64(byte = 2),
        Rsa2048_OaepSha256_B64(byte = 3),
        Rsa2048_OaepSha1_B64(byte = 4),
        Rsa2048_OaepSha256_HmacSha256_B64(byte = 5),
        Rsa2048_OaepSha1_HmacSha256_B64(byte = 6),
    }

    fun decode2(
        cipher: String,
        symmetricCryptoKey: SymmetricCryptoKey2? = null,
        asymmetricCryptoKey: AsymmetricCryptoKey? = null,
    ): DecodeResult

    fun encode2(
        cipherType: Type,
        plainText: ByteArray,
        symmetricCryptoKey: SymmetricCryptoKey2? = null,
        asymmetricCryptoKey: AsymmetricCryptoKey? = null,
    ): String
}
