package com.artemchep.keyguard.common.util

internal const val SHA256_FINGERPRINT_BYTES = 32

private val ColonHexFormat = HexFormat {
    upperCase = true
    bytes.byteSeparator = ":"
}

internal fun ByteArray.toColonHex(): String = toHexString(ColonHexFormat)

internal fun String.normalizeSha256FingerprintOrNull(): String? =
    sha256FingerprintBytesOrNull()?.toColonHex()

internal fun String.sha256FingerprintBytesOrNull(): ByteArray? {
    val hex = trim().replace(":", "").uppercase()
    if (hex.length != SHA256_FINGERPRINT_BYTES * 2 || !hex.all { it.isHexDigit() }) return null
    return hex.hexToByteArray()
}
