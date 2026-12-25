package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// Name record { 1 salt: 16 random bytes, 2 name: text, at most 256
// bytes }. It is not signed: the statement that names its id is.

private const val SALT = 1
private const val NAME = 2
private val NAME_RECORD_FIELDS = setOf(SALT, NAME)

/** A name record's salt. */
internal const val SALT_SIZE = 16

/** The most bytes a name holds, as UTF-8. */
internal const val NAME_LIMIT = 256

internal fun nameFits(name: String): Boolean = name.encodeToByteArray().size <= NAME_LIMIT

/** A name record as written: 16 random bytes of [salt], and the [name]. */
data class NameRecordFields(
    val salt: PublicBytes,
    val name: String,
)

/**
 * A name record as read: the bytes it was read from, its id and its fields.
 *
 * @property id `H("name", the record's bytes)`: what a `genesis`, a `personAdd` or a `rename` names.
 */
class NameRecordObject internal constructor(
    bytes: ByteArray,
    val id: Id,
    val fields: NameRecordFields,
) {
    private val bytes = bytes.copyOf()

    /** A copy of the bytes it was read from. */
    fun toByteArray(): ByteArray = bytes.copyOf()
}

/** Reads and writes name records. */
class NameRecords(private val primitives: Primitives) {
    /** Reads [bytes] as a name record. */
    fun read(bytes: ByteArray): Read<NameRecordObject> = decoded(bytes, "name record").then { item ->
        readLayout { findings ->
            val fields = findings.fields(item, "name record", NAME_RECORD_FIELDS)
            val salt = fields?.publicBytes(SALT, SALT_SIZE)
            val name = fields?.text(NAME)
            when {
                salt == null || name == null -> null

                !nameFits(name) ->
                    findings.malformed("name record: the name is longer than $NAME_LIMIT bytes")

                else -> NameRecordFields(salt, name)
            }
        }.then { fields -> Read.Ok(NameRecordObject(bytes, idOf(bytes), fields)) }
    }

    /** Even a record that waits is identified by its original bytes. */
    internal fun idOf(bytes: ByteArray): Id = Id.of(primitives.hash(Labels.NAME, bytes))

    /** A record with a fresh salt for a [name] the writer has checked with [nameFits]. */
    internal fun create(name: String): Pair<ByteArray, Id> {
        val salt = PublicBytes(primitives.crypto.randomBytes(SALT_SIZE))
        val bytes = write(NameRecordFields(salt, name))
        return bytes to idOf(bytes)
    }

    /** Writes a name record of [fields]. */
    fun write(fields: NameRecordFields): ByteArray {
        require(fields.salt.size == SALT_SIZE) { "A name record's salt is $SALT_SIZE bytes." }
        return encodeCbor(cborMap(SALT to fields.salt.cbor(), NAME to CborText(fields.name)))
    }
}
