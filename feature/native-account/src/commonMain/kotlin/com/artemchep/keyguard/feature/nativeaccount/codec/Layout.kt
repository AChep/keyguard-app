package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// What every layout of format 1 shares: ids, the version, the reading
// of a map's fields with the rule for keys a build does not know, and the signed object.

/** An id. */
internal const val ID_SIZE = 32

/** An item's id. */
internal const val ITEM_ID_SIZE = 16

/**
 * An Ed25519 signature: a device's on its entries, and the first part of
 * `PSign`.
 */
internal const val SIGNATURE_SIZE = 64

/** An ML-DSA-65 signature, the second part of `PSign`. */
internal const val PQ_SIGNATURE_SIZE = 3_309

/**
 * `PSign`: Ed25519 then ML-DSA-65, 3,373 bytes. A person's signature, and
 * a device's signature on its enrollment, mailbox items and session proofs.
 */
internal const val PERSON_SIGNATURE_SIZE = SIGNATURE_SIZE + PQ_SIGNATURE_SIZE

/** Permanent identifier of the original layout and algorithms. Add a codec for a successor. */
internal const val FORMAT_VERSION = 1uL

/** Key 1 of every signed body. */
internal const val KEY_V = 1

/**
 * What reading one object's layout found: the first malformation, and whether a map held an
 * even key the build does not know. A malformation anywhere makes the object malformed; an
 * unknown even key makes an object that is otherwise well formed wait. So the answer does not
 * depend on the order in which the fields are read.
 */
internal class Findings {
    private var malformation: String? = null
    private var needed = false

    /** Records [reason], unless an earlier one is recorded; returns null to stop the field. */
    fun malformed(reason: String): Nothing? {
        if (malformation == null) malformation = reason
        return null
    }

    /** Records an even key the build does not know. */
    fun need() {
        needed = true
    }

    /** The answer for [value], read with these findings. */
    fun <T : Any> answer(value: T?): Read<T> {
        val reason = malformation
        return when {
            reason != null -> Read.Malformed(reason)
            needed -> Read.Waits
            value == null -> Read.Malformed("nothing read")
            else -> Read.Ok(value)
        }
    }
}

/** Reads one layout with fresh [Findings]. */
internal inline fun <T : Any> readLayout(read: (Findings) -> T?): Read<T> {
    val findings = Findings()
    return findings.answer(read(findings))
}

/** [bytes] decoded as one item of the subset; refused bytes are malformed. */
internal fun decoded(
    bytes: ByteArray,
    name: String,
    limit: Int = OBJECT_LIMIT,
): Read<CborItem> = decodeCbor(bytes, limit).toRead(name)

private fun Decoded.toRead(name: String): Read<CborItem> = when (this) {
    is Decoded.Item -> Read.Ok(item)
    is Decoded.Refused -> Read.Malformed("$name: $reason")
}

/**
 * The fields of one map of a layout, named [name] in a reason. A key not in [known] is ignored
 * if it is odd, and makes the object wait if it is even. Each accessor
 * records a field of the wrong type, or a required field that is missing, as a malformation
 * and gives null.
 */
@Suppress("TooManyFunctions") // One accessor per type of field the layouts of format 1 use.
internal class Fields(
    private val findings: Findings,
    private val map: CborMap,
    private val name: String,
    known: Set<Int>,
) {
    init {
        val unknownEven = map.entries.keys.any { key ->
            key % 2uL == 0uL && (key > Int.MAX_VALUE.toULong() || key.toInt() !in known)
        }
        if (unknownEven) findings.need()
    }

    private fun required(key: Int): CborItem? =
        map.entries[key.toULong()] ?: findings.malformed("$name: field $key is missing")

    private fun optional(key: Int): CborItem? = map.entries[key.toULong()]

    /** The item of a required field. */
    fun item(key: Int): CborItem? = required(key)

    /** The item of a field that may be absent. */
    fun optionalItem(key: Int): CborItem? = optional(key)

    fun uint(key: Int): ULong? = required(key)?.let {
        (it as? CborUInt)?.value ?: findings.malformed("$name: field $key is not an unsigned integer")
    }

    fun bytes(
        key: Int,
        size: Int? = null,
    ): ByteArray? = required(key)?.let { byteString(it, key, size) }?.value

    fun optionalBytes(
        key: Int,
        size: Int? = null,
    ): ByteArray? = optional(key)?.let { byteString(it, key, size) }?.value

    fun id(key: Int): Id? = required(key)?.let { byteString(it, key, ID_SIZE) }?.toId()

    fun optionalId(key: Int): Id? = optional(key)?.let { byteString(it, key, ID_SIZE) }?.toId()

    fun publicBytes(
        key: Int,
        size: Int? = null,
    ): PublicBytes? = required(key)?.let { byteString(it, key, size) }?.toPublicBytes()

    fun optionalPublicBytes(
        key: Int,
        size: Int? = null,
    ): PublicBytes? = optional(key)?.let { byteString(it, key, size) }?.toPublicBytes()

    /**
     * [item] of the field [key] as a byte string, of [size] bytes if that is given. The reason
     * names the field, and is made only where the field is not one.
     */
    private fun byteString(
        item: CborItem,
        key: Int,
        size: Int?,
    ): CborBytes? {
        val bytes = item as? CborBytes ?: return findings.malformed("$name: field $key is not a byte string")
        return if (size == null || bytes.value.size == size) {
            bytes
        } else {
            findings.malformed("$name: field $key is not $size bytes")
        }
    }

    fun text(key: Int): String? = required(key)?.let {
        (it as? CborText)?.value ?: findings.malformed("$name: field $key is not text")
    }

    fun optionalBool(key: Int): Boolean? = optional(key)?.let {
        (it as? CborBool)?.value ?: findings.malformed("$name: field $key is not true or false")
    }

    /**
     * The text of a field added later under an odd key, as it came: null where it is absent,
     * of another type, or longer than [limit] bytes as UTF-8. It never makes the object
     * malformed: a build that cannot use the value ignores the field.
     */
    fun ignorableText(
        key: Int,
        limit: Int,
    ): String? = (optional(key) as? CborText)?.value?.takeIf { it.encodeToByteArray().size <= limit }

    /**
     * A list: absent is empty, and present and empty is malformed. It is
     * read in order, as it is written.
     */
    fun list(key: Int): List<CborItem> {
        val item = optional(key) ?: return emptyList()
        val items = (item as? CborList)?.items
        return when {
            items == null -> emptyList<CborItem>().also { findings.malformed("$name: field $key is not a list") }
            items.isEmpty() -> items.also { findings.malformed("$name: field $key is an empty list") }
            else -> items
        }
    }

    /** A list of byte strings of [size] bytes each, as ids. */
    fun ids(
        key: Int,
        size: Int = ID_SIZE,
    ): List<Id> = list(key).mapNotNull { byteString(it, key, size)?.toId() }

    /** A list of maps. */
    fun maps(key: Int): List<CborMap> = list(key).mapNotNull {
        it as? CborMap ?: findings.malformed("$name: field $key holds an element that is not a map")
    }

    /** A list of text strings. */
    fun texts(key: Int): List<String> = list(key).mapNotNull {
        (it as? CborText)?.value ?: findings.malformed("$name: field $key holds an element that is not text")
    }
}

/** [item] as an unsigned integer. */
internal fun Findings.uint(
    item: CborItem,
    name: String,
): ULong? = (item as? CborUInt)?.value ?: malformed("$name is not an unsigned integer")

/** [item] as a byte string, of [size] bytes if that is given. */
internal fun Findings.bytes(
    item: CborItem,
    size: Int?,
    name: String,
): ByteArray? {
    val bytes = (item as? CborBytes)?.value ?: return malformed("$name is not a byte string")
    return if (size == null || bytes.size == size) bytes else malformed("$name is not $size bytes")
}

/** [item] as a map, whose fields are [known]. */
internal fun Findings.fields(
    item: CborItem,
    name: String,
    known: Set<Int>,
): Fields? = (item as? CborMap)?.let { Fields(this, it, name, known) } ?: malformed("$name is not a map")

/** A map of [fields] for writing: a field that is null, or a list that is empty, is left out. */
internal fun cborMap(vararg fields: Pair<Int, CborItem?>): CborMap = CborMap(
    fields
        .filter { (_, item) -> item != null && !(item is CborList && item.items.isEmpty()) }
        .associate { (key, item) -> key.toULong() to requireNotNull(item) },
)

internal fun cborIds(ids: List<Id>): CborList = CborList(ids.map { CborBytes(it.toByteArray()) })

internal fun cborUInt(value: Int): CborUInt = CborUInt(value.toULong())

/**
 * A signed object: a list that starts with [body], a byte string that
 * holds an encoded map, [map]; the rest of the list is [signatures], as items.
 */
internal class SignedObject(
    val body: ByteArray,
    val map: CborMap,
    val signatures: List<CborItem>,
)

/**
 * The v1 signed layout: of a statement, a header or a recovery box, whose bytes are no secret,
 * so they decode with [decodePublicCbor] and its byte strings are [CborBytes.fresh]. Size and
 * version dispatch have already run.
 */
internal fun readSignedV1(
    bytes: ByteArray,
    name: String,
): Read<SignedObject> = decodePublicCbor(bytes).toRead(name).then { outer ->
    val items = (outer as? CborList)?.items
    val body = (items?.firstOrNull() as? CborBytes)?.value
    if (items == null || body == null) {
        Read.Malformed("$name: not a list that starts with a byte string")
    } else {
        decodePublicCbor(body).toRead("$name body").then { inner ->
            versioned(inner, name).then { Read.Ok(SignedObject(body, it, items.drop(1))) }
        }
    }
}

private fun versioned(
    item: CborItem,
    name: String,
): Read<CborMap> {
    val map = item as? CborMap
    val version = (map?.entries?.get(KEY_V.toULong()) as? CborUInt)?.value
    return when {
        map == null -> Read.Malformed("$name: the body is not a map")
        version == null -> Read.Malformed("$name: v is missing or not an unsigned integer")
        version > FORMAT_VERSION -> Read.Waits
        version < FORMAT_VERSION -> Read.Malformed("$name: v is below 1")
        else -> Read.Ok(map)
    }
}
