package com.artemchep.keyguard.feature.nativeaccount.model

import kotlin.jvm.JvmInline

/** The inputs to the signature, permission and key rules, without the decoded change. */
interface HeaderAuthority {
    val device: Id
    val auth: Id
    val key: KeyRef
    val signed: Boolean
}

/**
 * The header of an entry: one signed change to one item, in a chain. Its payload, the values,
 * is not an object of its own: a device holds it or not, see [Holdings.payloads].
 *
 * @property id the entry's id, the hash of the whole signed header.
 * @property device the device that wrote it, named by its `deviceAdd`.
 * @property auth what lets that device write: a `create`, a `grant` of edit, or the statement
 * that made the device's person, for that person's private part.
 * @property prev the previous entry of its chain; null in the first.
 * @property key the key it is written under.
 * @property signed whether the signature checked under the key of [device].
 * @property change what it changes, sealed under [key].
 */
data class EntryHeader(
    val id: Id,
    override val device: Id,
    override val auth: Id,
    val prev: Id?,
    override val key: KeyRef,
    override val signed: Boolean,
    val change: Change,
) : HeaderAuthority {
    /** The chain it is of: the entries of one device under one `auth`. */
    val chain: ChainId = ChainId(device, auth)
}

/**
 * What an entry changes (`what`).
 *
 * @property item the item it changes.
 * @property time its writer's clock; it only breaks ties.
 * @property set the fields it sets.
 * @property deleted the fields it deletes.
 * @property replaces the entries whose values it replaces.
 */
data class Change(
    val item: Id,
    val time: ULong,
    val set: Set<FieldPath>,
    val deleted: Set<FieldPath>,
    val replaces: Set<Id>,
) {
    /** The fields it sets or deletes. */
    val fields: Set<FieldPath>
        get() = when {
            deleted.isEmpty() -> set
            set.isEmpty() -> deleted
            else -> set + deleted
        }
}

/** A chain: the entries of one [device] under one [auth]. */
data class ChainId(
    val device: Id,
    val auth: Id,
)

/** A field of an item, named by its path into the item. */
@JvmInline
value class FieldPath(val value: String)

/** The key an entry's `gen` names. */
sealed interface KeyRef {
    /** A key of a collection, named by the hash of its record. */
    data class OfCollection(val key: Id) : KeyRef

    /**
     * The one key of [person]'s private part, which no statement declares. The format names it
     * by a hash of the person.
     */
    data class OfPrivatePart(val person: Id) : KeyRef
}

/** A key of a collection: the same key record in two collections makes two keys. */
data class CollectionKey(
    val collection: Id,
    val key: Id,
)

/**
 * An item: the same id in the same collection.
 *
 * @property collection the collection of the entries that change it; null where the device
 * holds no statement that names it.
 */
data class ItemKey(
    val collection: Id?,
    val item: Id,
)

/** A field of an item. */
data class FieldKey(
    val item: ItemKey,
    val path: FieldPath,
)
