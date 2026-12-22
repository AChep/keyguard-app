package com.artemchep.keyguard.util.encoding

/** RFC 4648 bit order. Callers handle any input normalization or separators. */
object Base32 {
    const val UPPER_CASE = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    const val LOWER_CASE = "abcdefghijklmnopqrstuvwxyz234567"

    private const val SYMBOL_BITS = 5
    private const val SYMBOL_MASK = (1 shl SYMBOL_BITS) - 1
    private const val BLOCK_LENGTH = 8

    fun encode(
        bytes: ByteArray,
        alphabet: String = UPPER_CASE,
        padded: Boolean = false,
    ): String = buildString {
        require(alphabet.length == 1 shl SYMBOL_BITS)
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl Byte.SIZE_BITS) or byte.toUByte().toInt()
            bits += Byte.SIZE_BITS
            while (bits >= SYMBOL_BITS) {
                bits -= SYMBOL_BITS
                append(alphabet[(buffer ushr bits) and SYMBOL_MASK])
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        if (bits > 0) {
            append(alphabet[buffer shl (SYMBOL_BITS - bits)])
        }
        if (padded) {
            while (length % BLOCK_LENGTH != 0) append('=')
        }
    }

    /**
     * Reads unpadded RFC 4648 text in either ASCII case. When [checkTrailingBits] is false,
     * returns all complete bytes and discards any leftover bits.
     */
    fun decodeOrNull(
        text: String,
        checkTrailingBits: Boolean = true,
    ): ByteArray? {
        val out = ByteArray((text.length.toLong() * SYMBOL_BITS / Byte.SIZE_BITS).toInt())
        var buffer = 0
        var bits = 0
        var index = 0
        for (char in text) {
            val value = when (char) {
                in 'a'..'z' -> char - 'a'
                in 'A'..'Z' -> char - 'A'
                in '2'..'7' -> char - '2' + ('Z' - 'A' + 1)
                else -> return null
            }
            buffer = (buffer shl SYMBOL_BITS) or value
            bits += SYMBOL_BITS
            if (bits >= Byte.SIZE_BITS) {
                bits -= Byte.SIZE_BITS
                out[index++] = (buffer ushr bits).toByte()
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        // A final symbol must contribute to a complete byte, with only zero bits left.
        return out.takeIf { !checkTrailingBits || (bits < SYMBOL_BITS && buffer == 0) }
    }
}
