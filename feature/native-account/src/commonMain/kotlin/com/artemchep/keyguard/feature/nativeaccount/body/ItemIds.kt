@file:Suppress("ReturnCount") // A reader of a UUID stops at the first character that makes it none.

package com.artemchep.keyguard.feature.nativeaccount.body

import com.artemchep.keyguard.feature.nativeaccount.codec.ITEM_ID_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** The bytes of a tag's id: the first 16 of a hash. */
private const val TAG_SIZE = 16

/** The groups of a UUID's text, in hexadecimal digits: 8-4-4-4-12. */
private val UUID_GROUPS = listOf(8, 4, 4, 4, 12)

private const val UUID_SEPARATOR = '-'
private const val BITS_PER_BYTE = 8

/** The bytes of a UUID of version 7 that its time fills: 48 bits of milliseconds. */
private const val UUID_TIME_BYTES = 6

/** The random bytes a UUID of version 7 takes here: 12 bits of `rand_a` and 62 of `rand_b`, rounded up. */
private const val UUID_RANDOM_BYTES = 10
private const val UUID_VERSION_7 = 0x70
private const val UUID_VARIANT = 0x80
private const val LOW_NIBBLE = 0x0f
private const val LOW_SIX_BITS = 0x3f

/** The byte of a UUID that holds its version in its high nibble, and the one that holds its variant. */
private const val UUID_VERSION_AT = 6
private const val UUID_VARIANT_AT = 8

/** A time of 48 bits at most. */
private val UUID_TIME_LIMIT = 1uL shl (UUID_TIME_BYTES * BITS_PER_BYTE)

/**
 * The ids of an item's body: an item's id as text, the id of a
 * person's view of an item, and the ids of the elements of a list, worked out or drawn.
 */
class ItemIds(private val primitives: Primitives) {
    /**
     * The id of a person's view of [item] of [collection], the id of its `create`: the first
     * 16 bytes of `H("mark", collection ‖ item)`.
     */
    fun view(
        collection: Id,
        item: Id,
    ): Id {
        val hash = primitives.hash(Labels.MARK, collection.toByteArray() + item.toByteArray())
        return Id.of(hash.copyOf(ITEM_ID_SIZE))
    }

    /**
     * The id of the tag [name] of [item] of [collection]: the first 16
     * bytes of `H("tag", collection ‖ item ‖ the name as UTF-8)`, in lower-case hexadecimal.
     * It is the same wherever the tag is added, so two people who add one tag add one element.
     */
    fun tag(
        collection: Id,
        item: Id,
        name: String,
    ): String {
        val data = collection.toByteArray() + item.toByteArray() + name.encodeToByteArray()
        return primitives.hash(Labels.TAG, data).copyOf(TAG_SIZE).toHexString()
    }

    /**
     * A drawn id: a UUID of version 7 (RFC 9562) whose first 48 bits are
     * [time], in milliseconds since 1970, and whose other bits the system's generator draws;
     * its 36 characters in lower case. So the ids of one list sort by the time they were drawn.
     */
    fun drawn(time: ULong): String {
        require(time < UUID_TIME_LIMIT) { "A UUID of version 7 holds a time of 48 bits." }
        val random = primitives.crypto.randomBytes(UUID_RANDOM_BYTES)
        val bytes = ByteArray(ITEM_ID_SIZE)
        for (at in 0 until UUID_TIME_BYTES) {
            bytes[at] = (time shr (BITS_PER_BYTE * (UUID_TIME_BYTES - 1 - at))).toByte()
        }
        random.copyInto(bytes, destinationOffset = UUID_TIME_BYTES)
        bytes[UUID_VERSION_AT] = (UUID_VERSION_7 or (bytes[UUID_VERSION_AT].toInt() and LOW_NIBBLE)).toByte()
        bytes[UUID_VARIANT_AT] = (UUID_VARIANT or (bytes[UUID_VARIANT_AT].toInt() and LOW_SIX_BITS)).toByte()
        return uuid(bytes)
    }

    companion object {
        /** The collection's own item, which holds its name at `/name`: all zeros. */
        val CollectionItem: Id = Id.of(ByteArray(ITEM_ID_SIZE))

        /** An item's id as text: the UUID of its 16 bytes, in lower case. */
        fun text(item: Id): String {
            val bytes = item.toByteArray()
            require(bytes.size == ITEM_ID_SIZE) { "An item's id is $ITEM_ID_SIZE bytes." }
            return uuid(bytes)
        }

        /** The item whose id [text] spells as a UUID, in either case; null where it is not one. */
        fun item(text: String): Id? {
            val digits = UUID_GROUPS.sum()
            if (text.length != digits + UUID_GROUPS.size - 1) return null
            var at = 0
            for ((index, group) in UUID_GROUPS.withIndex()) {
                if (index > 0 && text[at++] != UUID_SEPARATOR) return null
                if ((at until at + group).any { !isHexDigit(text[it]) }) return null
                at += group
            }
            return Id.of(text.filter { it != UUID_SEPARATOR }.lowercase().hexToByteArray())
        }

        /**
         * The id of a link to the item [text] names: that item's UUID in
         * lower case. Null where [text] is not a UUID.
         */
        fun link(text: String): String? = item(text)?.let(::text)

        /** A hex digit of ASCII: a digit of another script is none, whatever number it stands for. */
        private fun isHexDigit(char: Char): Boolean = char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'

        private fun uuid(bytes: ByteArray): String {
            val hex = bytes.toHexString()
            var at = 0
            return UUID_GROUPS.joinToString(separator = UUID_SEPARATOR.toString()) { group ->
                hex.substring(at, at + group).also { at += group }
            }
        }
    }
}
