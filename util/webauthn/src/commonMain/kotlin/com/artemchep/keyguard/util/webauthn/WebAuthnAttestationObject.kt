package com.artemchep.keyguard.util.webauthn

import com.artemchep.keyguard.util.webauthn.crypto.PasskeyPublicKey

private const val CBOR_BYTE_STRING_MAJOR_TYPE = 0x40
private const val CBOR_INLINE_LENGTH_LIMIT = 24
private const val CBOR_BYTE_STRING_UINT8_LENGTH: Byte = 0x58
private const val CBOR_BYTE_STRING_UINT16_LENGTH: Byte = 0x59

/**
 * The COSE_Key (RFC 9052 §7) for an ES256 / P-256 public key, from its 32-byte affine
 * coordinates [x] and [y]: a fixed CBOR map prefix, then X, a marker, then Y. This is the
 * exact byte layout the credential's `credentialPublicKey` must use inside attested
 * credential data.
 */
fun coseKeyEs256(
    x: ByteArray,
    y: ByteArray,
): ByteArray = "A5010203262001215820".hexToByteArray() + x + "225820".hexToByteArray() + y

/** EC2, ES384 (-35), P-384 (2), followed by two 48-byte affine coordinates. */
internal fun coseKeyEs384(
    x: ByteArray,
    y: ByteArray,
): ByteArray = "A501020338222002215830".hexToByteArray() + x + "225830".hexToByteArray() + y

/** EC2, ES512 (-36), P-521 (3), followed by two 66-byte affine coordinates. */
internal fun coseKeyEs512(
    x: ByteArray,
    y: ByteArray,
): ByteArray = "A501020338232003215842".hexToByteArray() + x + "225842".hexToByteArray() + y

/** RFC 9964 AKP public COSE_Key, {1: 7, 3: alg, -1: pub}, in CTAP2 canonical order. */
internal fun coseKeyMlDsa(key: PasskeyPublicKey.MlDsa): ByteArray {
    val algorithm = key.profile.signatureAlgorithm.coseValue
    // The COSE identifiers use CBOR's single-byte negative integer argument.
    return "A301070338".hexToByteArray() + algorithm.inv().toByte() +
        "20".hexToByteArray() + cborByteStringHeader(key.raw.size) + key.raw
}

/** OKP, EdDSA (-8), Ed25519 (6), followed by the 32-byte public key. */
internal fun coseKeyEdDsa(
    x: ByteArray,
): ByteArray = "A4010103272006215820".hexToByteArray() + x

/** RFC 8230 RSA public COSE_Key, {1: 3, 3: -257, -1: n, -2: e}, in CTAP2 canonical order. */
internal fun coseKeyRs256(
    modulus: ByteArray,
    exponent: ByteArray,
): ByteArray = "A401030339010020".hexToByteArray() + cborByteStringHeader(modulus.size) + modulus +
    "21".hexToByteArray() + cborByteStringHeader(exponent.size) + exponent

/**
 * The WebAuthn attestation object for "none" attestation:
 * CBOR `{ "fmt": "none", "attStmt": {}, "authData": <authData> }`
 * (WebAuthn L3 §8.7). Hand-encoded so there is no platform CBOR dependency.
 */
fun webAuthnNoneAttestationObject(
    authData: ByteArray,
): ByteArray = "a363666d74646e6f6e656761747453746d74a0686175746844617461".hexToByteArray() +
    cborByteStringHeader(authData.size) +
    authData

private fun cborByteStringHeader(size: Int): ByteArray = when {
    size < CBOR_INLINE_LENGTH_LIMIT -> byteArrayOf((CBOR_BYTE_STRING_MAJOR_TYPE or size).toByte())
    size <= UByte.MAX_VALUE.toInt() -> byteArrayOf(CBOR_BYTE_STRING_UINT8_LENGTH, size.toByte())
    size <= UShort.MAX_VALUE.toInt() -> byteArrayOf(
        CBOR_BYTE_STRING_UINT16_LENGTH,
        (size ushr Byte.SIZE_BITS).toByte(),
        size.toByte(),
    )
    else -> error("CBOR byte string too large to encode")
}
