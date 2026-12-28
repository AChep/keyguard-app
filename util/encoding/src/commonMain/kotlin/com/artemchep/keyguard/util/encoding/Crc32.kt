package com.artemchep.keyguard.util.encoding

/** Incremental CRC-32/ISO-HDLC, as used by PNG and ZIP. */
class Crc32 {
    private var state = -1

    /** Reading the checksum leaves the accumulator available for further updates. */
    val value: UInt
        get() = state.inv().toUInt()

    fun update(bytes: ByteArray) {
        for (byte in bytes) {
            state = (state ushr Byte.SIZE_BITS) xor table[(state xor byte.toInt()) and BYTE_MASK]
        }
    }

    private companion object {
        const val BYTE_MASK = 0xff
        const val POLYNOMIAL = 0xedb88320u

        val table = IntArray(BYTE_MASK + 1) { n ->
            var value = n
            repeat(Byte.SIZE_BITS) {
                value = (value ushr 1) xor if (value and 1 == 0) 0 else POLYNOMIAL.toInt()
            }
            value
        }
    }
}
