package com.artemchep.keyguard.provider.bitwarden.codec.blob

/**
 * A CBOR data item, kept as it was read so that it can be written back
 * unchanged: the sealed document of a cipher may hold values this app has no
 * model for.
 *
 * Only the definite-length forms that a sealed document uses are read. An item
 * of indefinite length is rejected, and so is anything after the first item.
 */
internal sealed interface CborValue {
    /** An unsigned integer, or with [negative] the integer `-1 - value`. */
    data class Integer(
        val value: ULong,
        val negative: Boolean = false,
    ) : CborValue

    class Bytes(
        val value: ByteArray,
    ) : CborValue {
        override fun equals(other: Any?): Boolean =
            other is Bytes && value.contentEquals(other.value)

        override fun hashCode(): Int = value.contentHashCode()
    }

    data class Text(
        val value: String,
    ) : CborValue

    data class Array(
        val items: List<CborValue>,
    ) : CborValue

    data class Map(
        val entries: List<Pair<CborValue, CborValue>>,
    ) : CborValue {
        /** The value of the text key [name], or `null` if there is none. */
        operator fun get(name: String): CborValue? =
            entries.firstOrNull { (it.first as? Text)?.value == name }?.second
    }

    data class Tag(
        val number: ULong,
        val value: CborValue,
    ) : CborValue

    /** A simple value or a float, as its initial byte and the bytes of its argument. */
    class Simple(
        val initialByte: Byte,
        val argument: ByteArray = EMPTY,
    ) : CborValue {
        override fun equals(other: Any?): Boolean =
            other is Simple &&
                initialByte == other.initialByte &&
                argument.contentEquals(other.argument)

        override fun hashCode(): Int = 31 * initialByte + argument.contentHashCode()
    }

    companion object {
        private val EMPTY = ByteArray(0)

        val False: CborValue = Simple(0xf4.toByte())
        val True: CborValue = Simple(0xf5.toByte())
        val Null: CborValue = Simple(0xf6.toByte())

        fun of(value: Boolean): CborValue = if (value) True else False

        fun of(value: Long): CborValue = if (value >= 0) {
            Integer(value.toULong())
        } else {
            Integer((-1 - value).toULong(), negative = true)
        }

        fun map(vararg entries: Pair<String, CborValue>): Map =
            Map(entries.map { (key, value) -> Text(key) to value })
    }
}

internal object CborCodec {
    private const val MAJOR_UNSIGNED = 0
    private const val MAJOR_NEGATIVE = 1
    private const val MAJOR_BYTES = 2
    private const val MAJOR_TEXT = 3
    private const val MAJOR_ARRAY = 4
    private const val MAJOR_MAP = 5
    private const val MAJOR_TAG = 6
    private const val MAJOR_SIMPLE = 7

    /** The initial byte of an item is its major type above its additional information. */
    private const val MAJOR_SHIFT = 5
    private const val INFO_MASK = 0x1f

    /** The additional information is the argument itself up to this value. */
    private const val INFO_DIRECT_MAX = 23

    /** The additional information of an argument that follows in one, two, four or eight bytes. */
    private const val INFO_UINT8 = 24
    private const val INFO_UINT16 = 25
    private const val INFO_UINT32 = 26
    private const val INFO_UINT64 = 27

    private const val BYTE_MASK = 0xff

    /** How deep a document nests at most. The sealed document of a cipher nests five deep. */
    private const val MAX_DEPTH = 32

    /** Decodes exactly one data item, or throws [IllegalArgumentException]. */
    fun decode(bytes: ByteArray): CborValue {
        val reader = Reader(bytes)
        val value = reader.read(depth = 0)
        require(reader.position == bytes.size) { "CBOR has data after its first item." }
        return value
    }

    fun encode(value: CborValue): ByteArray {
        val writer = Writer()
        writer.write(value)
        return writer.toByteArray()
    }

    private class Reader(
        private val bytes: ByteArray,
    ) {
        var position = 0
            private set

        fun read(depth: Int): CborValue {
            require(depth <= MAX_DEPTH) { "CBOR nests too deep." }
            val initialByte = byte()
            val major = (initialByte.toInt() and BYTE_MASK) ushr MAJOR_SHIFT
            val info = initialByte.toInt() and INFO_MASK
            if (major == MAJOR_SIMPLE) {
                return CborValue.Simple(initialByte, take(argumentBytes(info)))
            }
            val argument = argument(info)
            return when (major) {
                MAJOR_UNSIGNED -> CborValue.Integer(argument)
                MAJOR_NEGATIVE -> CborValue.Integer(argument, negative = true)
                MAJOR_BYTES -> CborValue.Bytes(take(length(argument)))
                MAJOR_TEXT -> CborValue.Text(text(length(argument)))

                MAJOR_ARRAY -> CborValue.Array(
                    List(length(argument)) { read(depth + 1) },
                )

                MAJOR_MAP -> CborValue.Map(
                    List(length(argument)) { read(depth + 1) to read(depth + 1) },
                )

                else -> CborValue.Tag(argument, read(depth + 1))
            }
        }

        private fun byte(): Byte {
            require(position < bytes.size) { "CBOR ends too early." }
            return bytes[position++]
        }

        private fun take(count: Int): ByteArray {
            require(count <= bytes.size - position) { "CBOR ends too early." }
            return bytes.copyOfRange(position, position + count).also { position += count }
        }

        /** Decodes the next [count] bytes in place, without one more copy of what may be a secret. */
        private fun text(count: Int): String = try {
            bytes.decodeToString(position, position + count, throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("CBOR text is not UTF-8.")
        }.also { position += count }

        private fun argumentBytes(info: Int): Int = when (info) {
            in 0..INFO_DIRECT_MAX -> 0
            INFO_UINT8 -> UByte.SIZE_BYTES
            INFO_UINT16 -> UShort.SIZE_BYTES
            INFO_UINT32 -> UInt.SIZE_BYTES
            INFO_UINT64 -> ULong.SIZE_BYTES
            // 28 to 30 are reserved, and 31 is an indefinite length or its break.
            else -> throw IllegalArgumentException("CBOR item of an unsupported form.")
        }

        private fun argument(info: Int): ULong {
            val count = argumentBytes(info)
            if (count == 0) return info.toULong()
            require(count <= bytes.size - position) { "CBOR ends too early." }
            var value = 0uL
            repeat(count) {
                value = (value shl Byte.SIZE_BITS) or (bytes[position++].toULong() and BYTE_MASK.toULong())
            }
            return value
        }

        /** Every item takes at least a byte, which bounds the length of a string or a list. */
        private fun length(argument: ULong): Int {
            require(argument <= (bytes.size - position).toULong()) { "CBOR ends too early." }
            return argument.toInt()
        }
    }

    private class Writer {
        private var bytes = ByteArray(256)
        private var size = 0

        /** Returns what was written. The writer keeps no copy of it, see [append]. */
        fun toByteArray(): ByteArray = bytes.copyOf(size).also { bytes.fill(0) }

        fun write(value: CborValue) {
            when (value) {
                is CborValue.Integer -> head(
                    major = if (value.negative) MAJOR_NEGATIVE else MAJOR_UNSIGNED,
                    argument = value.value,
                )

                is CborValue.Bytes -> {
                    head(MAJOR_BYTES, value.value.size.toULong())
                    append(value.value)
                }

                is CborValue.Text -> {
                    val utf8 = value.value.encodeToByteArray()
                    head(MAJOR_TEXT, utf8.size.toULong())
                    append(utf8)
                    utf8.fill(0)
                }

                is CborValue.Array -> {
                    head(MAJOR_ARRAY, value.items.size.toULong())
                    value.items.forEach(::write)
                }

                is CborValue.Map -> {
                    head(MAJOR_MAP, value.entries.size.toULong())
                    value.entries.forEach { (key, item) ->
                        write(key)
                        write(item)
                    }
                }

                is CborValue.Tag -> {
                    head(MAJOR_TAG, value.number)
                    write(value.value)
                }

                is CborValue.Simple -> {
                    append(byteArrayOf(value.initialByte))
                    append(value.argument)
                }
            }
        }

        /** Writes the head of an item with the shortest form of its argument. */
        private fun head(
            major: Int,
            argument: ULong,
        ) {
            val (info, count) = when {
                argument <= INFO_DIRECT_MAX.toULong() -> argument.toInt() to 0
                argument <= UByte.MAX_VALUE -> INFO_UINT8 to UByte.SIZE_BYTES
                argument <= UShort.MAX_VALUE -> INFO_UINT16 to UShort.SIZE_BYTES
                argument <= UInt.MAX_VALUE -> INFO_UINT32 to UInt.SIZE_BYTES
                else -> INFO_UINT64 to ULong.SIZE_BYTES
            }
            val head = ByteArray(1 + count)
            head[0] = ((major shl MAJOR_SHIFT) or info).toByte()
            for (index in 0 until count) {
                head[1 + index] = (argument shr (Byte.SIZE_BITS * (count - 1 - index))).toByte()
            }
            append(head)
        }

        private fun append(data: ByteArray) {
            if (bytes.size - size < data.size) {
                // A document holds secrets, so the buffer it outgrows is wiped.
                val grown = bytes.copyOf(maxOf(bytes.size * 2, size + data.size))
                bytes.fill(0)
                bytes = grown
            }
            data.copyInto(bytes, destinationOffset = size)
            size += data.size
        }
    }
}
