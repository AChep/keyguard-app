package com.artemchep.keyguard.feature.p2psync.crypto

import com.artemchep.keyguard.util.encoding.Base32
import kotlin.io.encoding.Base64

/** The text encodings of keys, hashes and codes used on the wire. */
object P2pEncoding {
    private val base64UrlWriter = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    private val base64UrlReader = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

    /** Encodes [bytes] as base64url without padding. */
    fun base64Url(bytes: ByteArray): String = base64UrlWriter.encode(bytes)

    /** Decodes base64url text with or without padding, or returns `null` if it is not valid. */
    fun base64UrlOrNull(text: String): ByteArray? = try {
        base64UrlReader.decode(text)
    } catch (expected: IllegalArgumentException) {
        null
    }

    /**
     * Decodes base64url text that is canonical, the one text [base64Url] writes for its
     * bytes: unpadded, with no stray bits. Returns `null` for any other text.
     */
    fun canonicalBase64UrlOrNull(text: String): ByteArray? =
        base64UrlOrNull(text)?.takeIf { base64Url(it) == text }

    /** Encodes [bytes] as lowercase RFC 4648 base32 without padding. */
    fun base32(bytes: ByteArray): String = Base32.encode(bytes, alphabet = Base32.LOWER_CASE)

    /** Encodes [bytes] as uppercase RFC 4648 base32 without padding. */
    fun base32UpperCase(bytes: ByteArray): String = Base32.encode(bytes)

    /**
     * Decodes RFC 4648 base32 text without padding, in either case. Returns `null` for any
     * text that is not the encoding of some bytes: another character, a length no bytes
     * encode to, or stray bits.
     */
    fun base32OrNull(text: String): ByteArray? = Base32.decodeOrNull(text)

    /** Encodes [bytes] as lowercase hexadecimal. */
    fun hex(bytes: ByteArray): String = bytes.toHexString()
}
