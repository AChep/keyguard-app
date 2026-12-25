@file:Suppress("ReturnCount") // A reader stops at the first field it cannot read: the object is malformed then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// The keys part of a statement.
//
//     keys   = { 1 after: [id], 2 new: [record], 3 boxes: [box] }
//     record = { 1 collection: id, 2 commit: 32 bytes, 3 after: [id] }
//     box    = { 1 person: id, 2 holds: [key id], 3 sealed: bytes }

private const val KEYS_AFTER = 1
private const val KEYS_NEW = 2
private const val KEYS_BOXES = 3

private const val RECORD_COLLECTION = 1
private const val RECORD_COMMIT = 2
private const val RECORD_AFTER = 3

private const val BOX_PERSON = 1
private const val BOX_HOLDS = 2
private const val BOX_SEALED = 3

private val KEYS_FIELDS = setOf(KEYS_AFTER, KEYS_NEW, KEYS_BOXES)
private val RECORD_FIELDS = setOf(RECORD_COLLECTION, RECORD_COMMIT, RECORD_AFTER)
private val BOX_FIELDS = setOf(BOX_PERSON, BOX_HOLDS, BOX_SEALED)

/**
 * The keys part of a statement, as written.
 *
 * @property after the removals that no key it declares is closed by.
 * @property new the records of the keys it declares.
 * @property boxes its keyboxes.
 */
data class KeysFields(
    val after: List<Id>,
    val new: List<KeyRecord>,
    val boxes: List<KeyboxFields>,
) {
    companion object {
        /** A keys part that holds nothing: it is left out of its statement. */
        val None = KeysFields(after = emptyList(), new = emptyList(), boxes = emptyList())
    }
}

/**
 * The public record of a key.
 *
 * @property collection the key's collection; null in a `create`, whose record names none.
 * @property commit `H("key-commit", secret)`.
 * @property after removals of its collection that do not close it, beside the statement's.
 */
data class KeyRecord(
    val collection: Id?,
    val commit: PublicBytes,
    val after: List<Id>,
)

/**
 * A keybox: the secrets of the keys in [holds], in that order, sealed to
 * [person].
 */
data class KeyboxFields(
    val person: Id,
    val holds: List<Id>,
    val sealed: PublicBytes,
)

/**
 * Reads a keys part. One that would hold nothing is left out, so a map with no key at all is
 * malformed, as an empty list is. In a `create` ([inCreate]) a
 * record's `collection` is not read.
 */
internal fun Findings.keysFields(
    item: CborItem,
    inCreate: Boolean,
): KeysFields? {
    if ((item as? CborMap)?.entries?.isEmpty() == true) return malformed("keys: present and empty")
    val fields = fields(item, "keys", KEYS_FIELDS) ?: return null
    return KeysFields(
        after = fields.ids(KEYS_AFTER),
        new = fields.maps(KEYS_NEW).mapNotNull { keyRecord(it, inCreate) },
        boxes = fields.maps(KEYS_BOXES).mapNotNull { keybox(it) },
    )
}

private fun Findings.keyRecord(
    map: CborMap,
    inCreate: Boolean,
): KeyRecord? {
    val fields = Fields(this, map, "key record", RECORD_FIELDS)
    val collection = if (inCreate) null else fields.id(RECORD_COLLECTION) ?: return null
    return KeyRecord(
        collection = collection,
        commit = fields.publicBytes(RECORD_COMMIT, KEY_SIZE) ?: return null,
        after = fields.ids(RECORD_AFTER),
    )
}

private fun Findings.keybox(map: CborMap): KeyboxFields? {
    val fields = Fields(this, map, "keybox", BOX_FIELDS)
    return KeyboxFields(
        person = fields.id(BOX_PERSON) ?: return null,
        holds = fields.ids(BOX_HOLDS),
        sealed = fields.publicBytes(BOX_SEALED) ?: return null,
    )
}

/** The keys part for writing; null where it holds nothing and is left out. */
internal fun KeysFields.toCbor(): CborMap? = if (this == KeysFields.None) null else toMap()

private fun KeysFields.toMap(): CborMap = cborMap(
    KEYS_AFTER to cborIds(after),
    KEYS_NEW to CborList(
        new.map { record ->
            cborMap(
                RECORD_COLLECTION to record.collection?.let { CborBytes(it.toByteArray()) },
                RECORD_COMMIT to CborBytes(record.commit.toByteArray()),
                RECORD_AFTER to cborIds(record.after),
            )
        },
    ),
    KEYS_BOXES to CborList(
        boxes.map { box ->
            cborMap(
                BOX_PERSON to CborBytes(box.person.toByteArray()),
                BOX_HOLDS to cborIds(box.holds),
                BOX_SEALED to CborBytes(box.sealed.toByteArray()),
            )
        },
    ),
)
