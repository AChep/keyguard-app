package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef

// The fields of an entry's header, of its `what` and of its payload.

/**
 * Where an entry is written: the fields of its header that are neither
 * sealed nor about its payload.
 *
 * @property acct the account.
 * @property dev the writer's `deviceAdd`.
 * @property auth a `create` or a `grant`; in a private part, the writer's own `genesis` or `personAdd`.
 * @property prev the previous entry of its chain; null in the first.
 * @property gen the id of the key it is written under.
 */
data class EntryPlace(
    val acct: Id,
    val dev: Id,
    val auth: Id,
    val prev: Id?,
    val gen: Id,
)

/** A header names its sealed payload by [payloadHash], null when it sets no paths. */
data class HeaderFields(
    val place: EntryPlace,
    val what: PublicBytes,
    val payloadHash: PublicBytes?,
)

/**
 * What an entry changes, as `what` holds it: `{ 1 item, 2 time, 3 set: [path], 4 del: [path], 5
 * replaces: [entry id] }`. The lists are as written: a value met again in one is skipped when
 * it is read ([toChange], [setPaths]).
 *
 * @property item the item, 16 bytes.
 * @property time its writer's clock.
 */
data class WhatFields(
    val item: Id,
    val time: ULong,
    val set: List<String>,
    val deleted: List<String>,
    val replaces: List<Id>,
) {
    /** The paths of [set], each once, in the order they are read. */
    val setPaths: List<String> get() = set.distinct()

    fun toChange(): Change = Change(
        item = item,
        time = time,
        set = set.mapTo(mutableSetOf(), ::FieldPath),
        deleted = deleted.mapTo(mutableSetOf(), ::FieldPath),
        replaces = replaces.toSet(),
    )
}

/**
 * One value of a payload: a path and the JSON of what it points to.
 * The value may be a secret: nothing prints it.
 */
class PayloadValue(
    val path: String,
    val value: String,
) {
    override fun equals(other: Any?): Boolean = other is PayloadValue && path == other.path && value == other.value

    override fun hashCode(): Int = 31 * path.hashCode() + value.hashCode()

    override fun toString(): String = "PayloadValue($path)"
}

/** A blob a value of the payload points to, with its [size] as stored. */
data class BlobRef(
    val id: Id,
    val size: ULong,
)

/** A payload as written: `{ 1 values: [[path, value]], 2 blobs: [[blob id, size]] }`. */
data class PayloadFields(
    val values: List<PayloadValue>,
    val blobs: List<BlobRef>,
)

/**
 * An entry's header as read: the bytes it was read from, its id, its signature and its fields.
 * Its `what` is sealed; [Entries.openWhat] opens it.
 *
 * @property id `H("id/entry", the header's bytes)`, signature included.
 * @property key the key `gen` names: the private part's key of `auth` where `gen` is
 * `H("id/key", 0x02 ‖ auth)`, otherwise a key of a collection.
 */
class HeaderObject internal constructor(
    bytes: ByteArray,
    val format: ULong,
    val id: Id,
    internal val body: ByteArray,
    val signature: PublicBytes,
    val fields: HeaderFields,
    val key: KeyRef,
) {
    private val bytes = bytes.copyOf()

    /** A copy of the bytes it was read from. */
    fun toByteArray(): ByteArray = bytes.copyOf()

    /**
     * The typed value the rules read, with [what] as opened. [signed] is what
     * [Signatures.checkEntry] found under the key of `dev`, or false if unchecked.
     */
    fun toEntryHeader(
        what: WhatFields,
        signed: Boolean,
    ): EntryHeader = EntryHeader(
        id = id,
        device = fields.place.dev,
        auth = fields.place.auth,
        prev = fields.place.prev,
        key = key,
        signed = signed,
        change = what.toChange(),
    )
}

/** What a device makes of bytes it is handed as an entry's payload. */
sealed interface PayloadMatch {
    /** They do not hash to the header's `hash`, or there is none: they are not its payload, and are refused. */
    data object NotThisPayload : PayloadMatch

    /**
     * They are its payload, and nobody can read it: they do not open, do not decode, or do not
     * hold exactly the paths of `set`. Every field in `set` shows as not received, for good.
     */
    data class Unreadable(val reason: String) : PayloadMatch

    /** They are its payload, and a map in it holds an even key the build does not know. */
    data object Waits : PayloadMatch

    /** They are its payload, read. */
    class Payload(val fields: PayloadFields) : PayloadMatch
}

/** An entry as written: its header and its payload, or null with no payload. */
class SealedEntry(
    val header: ByteArray,
    val payload: ByteArray?,
)
