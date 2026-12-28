package com.artemchep.keyguard.feature.nativeaccount.item

import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey

/** What a field shows. */
sealed interface Shown {
    /** Nothing: the item is deleted for good, or no entry that counts sets or deletes the field. */
    data object Absent : Shown

    /** The [entry] that wins deletes the field. */
    data class Deleted(val entry: Id) : Shown

    /** The value of the [entry] that wins. */
    data class Value(val entry: Id) : Shown

    /** The [entry] that wins has no payload on this device: never an older value in its place. */
    data class NotReceived(val entry: Id) : Shown
}

/** What the field [key] shows on a device that holds [holdings], of [fields]. */
fun shown(
    key: FieldKey,
    fields: Fields,
    purged: Set<ItemKey>,
    holdings: Holdings,
): Shown = shown(
    path = key.path,
    winner = fields.fields[key]?.winner?.let(holdings.headers::get),
    purged = key.item in purged,
    holdsPayload = holdings.payloads::contains,
)

/**
 * What a field at [path] shows, whose [winner] is the header of the entry
 * that wins it, if any, of an item that is [purged] or not. [holdsPayload] says whether the
 * device holds an entry's payload.
 */
fun shown(
    path: FieldPath,
    winner: EntryHeader?,
    purged: Boolean,
    holdsPayload: (Id) -> Boolean,
): Shown = if (purged || winner == null) {
    Shown.Absent
} else {
    shown(winner.id, path in winner.change.deleted, holdsPayload)
}

/** A paged rebuild keeps only the winner's id and the deletion flag. */
internal inline fun shown(
    winner: Id,
    deleted: Boolean,
    holdsPayload: (Id) -> Boolean,
): Shown = when {
    deleted -> Shown.Deleted(winner)
    holdsPayload(winner) -> Shown.Value(winner)
    else -> Shown.NotReceived(winner)
}
