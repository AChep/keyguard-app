package com.artemchep.keyguard.feature.nativeaccount.codec

// pad(m) is u32(length of m) ‖ m ‖ zeros, as long as the
// smallest of 256, 320, 384, 448, 512, 640, 768, 896, 1,024 … that holds it: four sizes for
// each doubling, with a floor of 256. It is the padding of linked devices.
//
// A message of a session is padded the same way, but with sizes from 32
// upward in steps of 32 to 256, then as there.

private const val LENGTH_SIZE = 4
private const val FLOOR = 256
private const val SMALLEST = 32
private const val STEP_BELOW_FLOOR = 32
private const val SIZES_PER_DOUBLING = 4
private const val BYTE_MASK = 0xff
private const val BITS_PER_BYTE = 8

/** The padded size of a payload of [length] bytes. The floor is 256. */
fun paddedSize(length: Int): Int = maxOf(FLOOR, bucket(LENGTH_SIZE + length))

/** The padded size of a message of a session of [length] bytes: the floor is 32. */
internal fun messagePaddedSize(length: Int): Int = bucket(LENGTH_SIZE + length)

/** The padding of linked devices: 32 bytes, then steps of 32 up to 256, then four sizes per doubling. */
private fun bucket(size: Int): Int {
    var next = SMALLEST
    while (next < size) next *= 2
    val step = if (next <= FLOOR) STEP_BELOW_FLOOR else next / 2 / SIZES_PER_DOUBLING
    return (size - 1) / step * step + step
}

/** `pad(m)` of a payload. */
fun pad(message: ByteArray): ByteArray = padTo(message, paddedSize(message.size))

/** `pad(m)` of a message of a session. */
internal fun padMessage(message: ByteArray): ByteArray = padTo(message, messagePaddedSize(message.size))

private fun padTo(
    message: ByteArray,
    size: Int,
): ByteArray {
    val padded = ByteArray(size)
    for (index in 0 until LENGTH_SIZE) {
        padded[index] = (message.size shr (BITS_PER_BYTE * (LENGTH_SIZE - 1 - index))).toByte()
    }
    message.copyInto(padded, destinationOffset = LENGTH_SIZE)
    return padded
}

/**
 * The message of [padded], or null where the bytes are not the size for the length they
 * declare, or the padding is not all zeros.
 */
internal fun unpad(padded: ByteArray): ByteArray? = unpadBy(padded, size = padded.size, sizeOf = ::paddedSize)

/**
 * The message of a session in the first [size] bytes of [padded], or null where they are not
 * the size for the length they declare, or the padding is not all zeros.
 */
internal fun unpadMessage(
    padded: ByteArray,
    size: Int = padded.size,
): ByteArray? = unpadBy(padded, size, ::messagePaddedSize)

private fun unpadBy(
    padded: ByteArray,
    size: Int,
    sizeOf: (Int) -> Int,
): ByteArray? {
    if (size < LENGTH_SIZE) return null
    val length = (0 until LENGTH_SIZE).fold(0L) { value, index ->
        (value shl BITS_PER_BYTE) or (padded[index].toLong() and BYTE_MASK.toLong())
    }
    val end = LENGTH_SIZE + length
    val fits = end <= size && sizeOf(length.toInt()) == size
    return if (fits && (end.toInt() until size).all { padded[it] == 0.toByte() }) {
        padded.copyOfRange(LENGTH_SIZE, end.toInt())
    } else {
        null
    }
}
