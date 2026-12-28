package com.artemchep.keyguard.feature.nativeaccount.model

/**
 * The id of a statement, an entry, a key or an item: opaque bytes.
 *
 * The order of two ids matters to the rules: of two values with one time the one with the
 * higher id wins, and a device writes under the open key with the
 * smallest id. Two ids compare as unsigned big-endian numbers: byte by byte, and of two ids
 * whose bytes agree as far as the shorter goes, the shorter is the smaller. So ids of one
 * width, the format's 32 bytes as well as shorter ones, compare as the numbers they spell.
 */
class Id private constructor(private val bytes: ByteArray) : Comparable<Id> {
    private val hash = bytes.contentHashCode()

    /** A copy of the bytes. */
    fun toByteArray(): ByteArray = bytes.copyOf()

    override fun compareTo(other: Id): Int {
        val common = minOf(bytes.size, other.bytes.size)
        val index = (0 until common).firstOrNull { bytes[it] != other.bytes[it] }
            ?: return bytes.size.compareTo(other.bytes.size)
        return bytes[index].toUByte().compareTo(other.bytes[index].toUByte())
    }

    override fun equals(other: Any?): Boolean = other is Id && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = hash

    /** The bytes in lowercase hexadecimal. */
    override fun toString(): String = bytes.toHexString()

    companion object {
        /** The id made of a copy of [bytes]. */
        fun of(bytes: ByteArray): Id {
            require(bytes.isNotEmpty()) { "An id has at least one byte." }
            return Id(bytes.copyOf())
        }

        /**
         * The id made of [bytes] itself, not a copy: an array the codec has just made of public
         * bytes, which nothing else holds or writes into.
         */
        internal fun owning(bytes: ByteArray): Id {
            require(bytes.isNotEmpty()) { "An id has at least one byte." }
            return Id(bytes)
        }

        /** The id whose bytes [text] spells in hexadecimal, as [toString] writes it. */
        fun parseHex(text: String): Id = of(text.hexToByteArray())
    }
}
