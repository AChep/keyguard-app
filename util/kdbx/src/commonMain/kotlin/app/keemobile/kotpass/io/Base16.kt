package app.keemobile.kotpass.io

internal fun ByteArray.encodeHex(): String = toHexString()

internal fun String.decodeHexToArray(): ByteArray {
    require(length % 2 == 0) { "Invalid hex string length." }
    firstOrNull { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }
        ?.let { throw IllegalArgumentException("Unexpected hex char: $it") }
    return hexToByteArray()
}
