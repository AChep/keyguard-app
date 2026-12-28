@file:Suppress("ReturnCount") // The reader stops at the first thing outside the subset.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * One item of the CBOR subset of format 1: unsigned
 * integers, byte strings, text strings, arrays, maps with unsigned integer keys, `false` and
 * `true`. Nothing else can be built, so whatever [encodeCbor] writes is in the subset.
 *
 * A byte or text string may hold a secret: neither prints its content.
 */
sealed interface CborItem

/** An unsigned integer, up to 2⁶⁴−1. */
data class CborUInt(val value: ULong) : CborItem

/**
 * A byte string. The array is the caller's, and is not copied.
 *
 * [fresh] where a decoder of public bytes made the array for it alone ([decodePublicCbor]): the
 * codec may then keep the array in an [Id] or a [PublicBytes] without another copy.
 */
class CborBytes private constructor(
    val value: ByteArray,
    internal val fresh: Boolean,
) : CborItem {
    constructor(value: ByteArray) : this(value, fresh = false)

    override fun equals(other: Any?): Boolean = other is CborBytes && value.contentEquals(other.value)

    override fun hashCode(): Int = value.contentHashCode()

    override fun toString(): String = "CborBytes(${value.size} bytes)"

    /** The id of this byte string: of its array itself where it is [fresh], else of a copy. */
    internal fun toId(): Id = if (fresh) Id.owning(value) else Id.of(value)

    /** This byte string as [PublicBytes]: its array itself where it is [fresh], else a copy. */
    internal fun toPublicBytes(): PublicBytes = if (fresh) PublicBytes.owning(value) else PublicBytes(value)

    internal companion object {
        /** A byte string of an array a decoder of public bytes has just made, which nothing else holds. */
        fun fresh(value: ByteArray): CborBytes = CborBytes(value, fresh = true)
    }
}

/** A text string. */
class CborText(val value: String) : CborItem {
    override fun equals(other: Any?): Boolean = other is CborText && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = "CborText(${value.length} chars)"
}

/** An array. */
data class CborList(val items: List<CborItem>) : CborItem

/** A map. Its keys are written in ascending order, whatever the order of [entries]. */
data class CborMap(val entries: Map<ULong, CborItem>) : CborItem

/** `false` or `true`. */
data class CborBool(val value: Boolean) : CborItem

/** What decoding gives: the item, or why the bytes are not one item of the subset. */
sealed interface Decoded {
    data class Item(val item: CborItem) : Decoded

    data class Refused(val reason: String) : Decoded
}

/** Nothing is larger than this, counted on the object as it is passed on. */
const val OBJECT_LIMIT: Int = 262_144

/** The most arrays or maps an item may have around it. */
private const val NESTING_LIMIT = 16

internal const val MAJOR_UINT = 0
private const val MAJOR_NEGATIVE = 1
internal const val MAJOR_BYTES = 2
private const val MAJOR_TEXT = 3
internal const val MAJOR_ARRAY = 4
internal const val MAJOR_MAP = 5
private const val MAJOR_TAG = 6
private const val MAJOR_SIMPLE = 7

private const val MAJOR_SHIFT = 5
private const val INFO_MASK = 0x1f
private const val INFO_ONE_BYTE = 24
private const val INFO_EIGHT_BYTES = 27
private const val SIMPLE_FALSE = 20
private const val SIMPLE_TRUE = 21
private const val BYTE_MASK = 0xff
private const val BITS_PER_BYTE = 8

/** The sizes of an argument after the initial byte, for additional information 24 to 27. */
private val ARGUMENT_SIZES = listOf(1, 2, 4, 8)

/** The one encoding of [item]. */
fun encodeCbor(item: CborItem): ByteArray {
    val out = ByteSink()
    write(out, item)
    return out.toByteArray()
}

private fun write(
    out: ByteSink,
    item: CborItem,
) {
    when (item) {
        is CborUInt -> writeHead(out, MAJOR_UINT, item.value)

        is CborBytes -> {
            writeHead(out, MAJOR_BYTES, item.value.size.toULong())
            out.write(item.value)
        }

        is CborText -> {
            val bytes = item.value.encodeToByteArray()
            writeHead(out, MAJOR_TEXT, bytes.size.toULong())
            out.write(bytes)
        }

        is CborList -> {
            writeHead(out, MAJOR_ARRAY, item.items.size.toULong())
            item.items.forEach { write(out, it) }
        }

        is CborMap -> {
            writeHead(out, MAJOR_MAP, item.entries.size.toULong())
            item.entries.keys.sorted().forEach { key ->
                writeHead(out, MAJOR_UINT, key)
                write(out, item.entries.getValue(key))
            }
        }

        is CborBool -> out.write((MAJOR_SIMPLE shl MAJOR_SHIFT) or if (item.value) SIMPLE_TRUE else SIMPLE_FALSE)
    }
}

/** Signed objects carry the body followed by one or two signatures in signing order. */
internal fun signedObject(
    body: ByteArray,
    signature: ByteArray,
    secondSignature: ByteArray? = null,
): ByteArray {
    val items = listOfNotNull(CborBytes(body), CborBytes(signature), secondSignature?.let(::CborBytes))
    return encodeCbor(CborList(items))
}

/**
 * Exact CBOR size of a [signedObject], each part a byte string. The array
 * head is one byte in either case. Use the encoder's head widths for the strings.
 */
internal fun signedObjectSize(
    bodySize: Int,
    signatureSize: Int,
    signatures: Int = 1,
): Int {
    fun byteStringSize(size: Int) = cborHeadSize(size.toULong()) + size
    return 1 + byteStringSize(bodySize) + signatures * byteStringSize(signatureSize)
}

/** Length of the deterministic CBOR head, including the initial byte. */
internal fun cborHeadSize(argument: ULong): Int = if (argument < INFO_ONE_BYTE.toULong()) {
    1
} else {
    1 + ARGUMENT_SIZES.first { it == ULong.SIZE_BYTES || argument < 1uL shl (BITS_PER_BYTE * it) }
}

/** A head in its shortest form: the argument in the initial byte below 24, else in 1, 2, 4 or 8 bytes. */
private fun writeHead(
    out: ByteSink,
    major: Int,
    argument: ULong,
) {
    val initial = major shl MAJOR_SHIFT
    val size = cborHeadSize(argument) - 1
    if (size == 0) {
        out.write(initial or argument.toInt())
        return
    }
    out.write(initial or (INFO_ONE_BYTE + ARGUMENT_SIZES.indexOf(size)))
    for (index in size - 1 downTo 0) {
        out.write((argument shr (BITS_PER_BYTE * index)).toInt() and BYTE_MASK)
    }
}

/**
 * Decodes [bytes] as exactly one item of the subset, and refuses everything else: unsupported
 * CBOR forms, bytes after the item, an item with more than 16 arrays or maps around it, and
 * more than [limit] bytes: [OBJECT_LIMIT] for an object, the largest message for a message of a
 * session. Never throws.
 */
fun decodeCbor(
    bytes: ByteArray,
    limit: Int = OBJECT_LIMIT,
): Decoded = decodeCbor(bytes, limit, taken = null)

/**
 * [decodeCbor], which hands [taken] each array it copies out of [bytes], as it is made: whatever
 * the answer, a refusal halfway through too, the caller can wipe every copy of what [bytes] held.
 */
internal fun decodeCbor(
    bytes: ByteArray,
    limit: Int,
    taken: ((ByteArray) -> Unit)?,
): Decoded = decodeCbor(bytes, limit, taken, fresh = false)

/**
 * [decodeCbor] of bytes that are no secret, a statement or a header: each byte string it gives
 * holds an array made for it alone ([CborBytes.fresh]), which the codec keeps without another
 * copy. Never for bytes that may hold a secret: those decode with [decodeCbor], which copies.
 */
internal fun decodePublicCbor(
    bytes: ByteArray,
    limit: Int = OBJECT_LIMIT,
): Decoded = decodeCbor(bytes, limit, taken = null, fresh = true)

private fun decodeCbor(
    bytes: ByteArray,
    limit: Int,
    taken: ((ByteArray) -> Unit)?,
    fresh: Boolean,
): Decoded {
    if (bytes.size > limit) return Decoded.Refused("larger than $limit bytes")
    val reader = CborReader(bytes, taken, fresh = fresh)
    val item = reader.item(depth = 0)
    val refused = reader.refused
    return when {
        refused != null -> Decoded.Refused(refused)
        item == null -> Decoded.Refused("not an item")
        !reader.atEnd -> Decoded.Refused("bytes after the item")
        else -> Decoded.Item(item)
    }
}

/** The major type and argument of an item's head. */
internal class Head(
    val major: Int,
    val argument: ULong,
)

/**
 * Reads items of the subset from [bytes], from [start] to [end]. A method that meets anything
 * else records why in [refused] and returns null; after that nothing more is read.
 */
internal class CborReader(
    private val bytes: ByteArray,
    /** Told of each array copied out of [bytes], as it is made. */
    private val taken: ((ByteArray) -> Unit)? = null,
    start: Int = 0,
    private val end: Int = bytes.size,
    /** The byte strings it reads are [CborBytes.fresh]: never where [taken] wipes what it copies. */
    fresh: Boolean = false,
) {
    private var position = start

    private val fresh = fresh && taken == null

    var refused: String? = null
        private set

    val atEnd: Boolean get() = position == end

    private fun refuse(reason: String): Nothing? {
        if (refused == null) refused = reason
        return null
    }

    /**
     * The next head: a major type and its argument in the shortest form. Simple values come
     * back as major type 7 with their additional information; only `false` and `true` pass.
     */
    fun head(): Head? {
        if (position >= end) return refuse("truncated")
        val initial = bytes[position++].toInt() and BYTE_MASK
        val major = initial shr MAJOR_SHIFT
        val info = initial and INFO_MASK
        return when {
            major == MAJOR_NEGATIVE -> refuse("a negative integer")

            major == MAJOR_TAG -> refuse("a tag")

            major == MAJOR_SIMPLE && info != SIMPLE_FALSE && info != SIMPLE_TRUE ->
                refuse("a simple value other than false and true, or a float")

            major == MAJOR_SIMPLE || info < INFO_ONE_BYTE -> Head(major, info.toULong())

            info > INFO_EIGHT_BYTES -> refuse("an indefinite length")

            else -> longArgument(major, size = 1 shl (info - INFO_ONE_BYTE))
        }
    }

    private fun longArgument(
        major: Int,
        size: Int,
    ): Head? {
        if (end - position < size) return refuse("truncated")
        var argument = 0uL
        repeat(size) {
            argument = (argument shl BITS_PER_BYTE) or (bytes[position++].toULong() and BYTE_MASK.toULong())
        }
        val shortest = if (size == 1) {
            argument >= INFO_ONE_BYTE.toULong()
        } else {
            argument >= 1uL shl (BITS_PER_BYTE * size / 2)
        }
        return if (shortest) Head(major, argument) else refuse("an integer or a length not in its shortest form")
    }

    /** The next item, with [depth] arrays or maps around it. */
    fun item(depth: Int): CborItem? {
        if (depth > NESTING_LIMIT) return refuse("more than $NESTING_LIMIT arrays or maps around an item")
        val head = head() ?: return null
        return when (head.major) {
            MAJOR_UINT -> CborUInt(head.argument)
            MAJOR_BYTES -> take(head.argument)?.let { if (fresh) CborBytes.fresh(it) else CborBytes(it) }
            MAJOR_TEXT -> take(head.argument)?.let(::text)
            MAJOR_ARRAY -> list(head.argument, depth)
            MAJOR_MAP -> map(head.argument, depth)
            else -> CborBool(head.argument == SIMPLE_TRUE.toULong())
        }
    }

    /** The next [length] bytes. */
    fun take(length: ULong): ByteArray? {
        if (length > (end - position).toULong()) return refuse("truncated")
        val until = position + length.toInt()
        return bytes.copyOfRange(position, until).also {
            taken?.invoke(it)
            position = until
        }
    }

    /** A reader of the next [length] bytes in place, which copies nothing of them; this one goes past them. */
    fun nested(length: ULong): CborReader? {
        if (length > (end - position).toULong()) return refuse("truncated")
        val start = position
        position += length.toInt()
        return CborReader(bytes, taken, start, position, fresh)
    }

    private fun text(raw: ByteArray): CborText? = try {
        CborText(raw.decodeToString(throwOnInvalidSequence = true))
    } catch (_: CharacterCodingException) {
        refuse("text that is not UTF-8")
    }

    private fun list(
        count: ULong,
        depth: Int,
    ): CborList? {
        // Each item takes at least one byte.
        if (count > (end - position).toULong()) return refuse("truncated")
        val items = ArrayList<CborItem>(count.toInt())
        repeat(count.toInt()) {
            items += item(depth + 1) ?: return null
        }
        return CborList(items)
    }

    private fun map(
        count: ULong,
        depth: Int,
    ): CborMap? {
        if (count > (end - position).toULong()) return refuse("truncated")
        val entries = LinkedHashMap<ULong, CborItem>()
        var last: ULong? = null
        repeat(count.toInt()) {
            val isUInt = position < end && (bytes[position].toInt() and BYTE_MASK) shr MAJOR_SHIFT == MAJOR_UINT
            if (!isUInt) return refuse("a map key that is not an unsigned integer")
            val key = (item(depth + 1) as? CborUInt)?.value ?: return null
            if (last != null && key <= last) return refuse("map keys not ascending, or a key twice")
            last = key
            entries[key] = item(depth + 1) ?: return null
        }
        return CborMap(entries)
    }
}

/** Collects bytes; the common library has no stream. */
private class ByteSink {
    private var buffer = ByteArray(INITIAL_CAPACITY)
    private var size = 0

    fun write(byte: Int) {
        ensure(1)
        buffer[size++] = byte.toByte()
    }

    fun write(bytes: ByteArray) {
        ensure(bytes.size)
        bytes.copyInto(buffer, destinationOffset = size)
        size += bytes.size
    }

    private fun ensure(more: Int) {
        if (size + more <= buffer.size) return
        val grown = buffer.copyOf(maxOf(buffer.size * 2, size + more))
        buffer.fill(0)
        buffer = grown
    }

    /** The bytes written; the buffer, which may have held a secret, is wiped. */
    fun toByteArray(): ByteArray = buffer.copyOf(size).also { buffer.fill(0) }

    private companion object {
        const val INITIAL_CAPACITY = 64
    }
}
