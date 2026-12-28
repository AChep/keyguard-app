package com.artemchep.keyguard.feature.nativeaccount.codec

/** Unpadded RFC 4648 base32 for pairing and recovery codes. Recovery text stays in wipeable arrays. */
internal object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val BITS = 5
    private const val MASK = 0x1f
    private const val BYTE_BITS = 8
    private const val BYTE_MASK = 0xff

    fun length(bytes: Int): Int = (bytes * BYTE_BITS + BITS - 1) / BITS

    inline fun write(
        bytes: ByteArray,
        emit: (Char) -> Unit,
    ) {
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl BYTE_BITS) or (byte.toInt() and BYTE_MASK)
            bits += BYTE_BITS
            while (bits >= BITS) {
                bits -= BITS
                emit(ALPHABET[(buffer shr bits) and MASK])
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        if (bits > 0) emit(ALPHABET[buffer shl (BITS - bits)])
    }

    /** Accept either case. Reject invalid characters, impossible lengths and nonzero trailing bits. */
    @Suppress("ReturnCount") // Reject an impossible length before allocating or a bad character as it arrives.
    inline fun read(
        length: Int,
        charAt: (Int) -> Char,
    ): ByteArray? {
        if (length * BITS % BYTE_BITS >= BITS) return null
        val out = ByteArray(length * BITS / BYTE_BITS)
        var complete = false
        try {
            var buffer = 0
            var bits = 0
            var at = 0
            for (index in 0 until length) {
                val value = ALPHABET.indexOf(charAt(index).uppercaseChar())
                if (value < 0) return null
                buffer = (buffer shl BITS) or value
                bits += BITS
                if (bits >= BYTE_BITS) {
                    bits -= BYTE_BITS
                    out[at++] = (buffer shr bits).toByte()
                }
                buffer = buffer and ((1 shl bits) - 1)
            }
            complete = buffer == 0
            return out.takeIf { complete }
        } finally {
            if (!complete) out.fill(0)
        }
    }
}
