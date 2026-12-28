package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// The module's values as a trace writes them.

fun values(ids: Collection<Id>) = Part.Values(ids.map { it.toString() }.toSet())

fun <V> entries(
    map: Map<Id, V>,
    encode: (V) -> JsonElement,
) = Part.Entries(map.entries.associate { (id, value) -> id.toString() to encode(value) })

/** A set of ids, as a sorted list. */
fun ids(ids: Collection<Id>) = JsonArray(ids.sorted().map { JsonPrimitive(it.toString()) })

fun AccessLevel.code(): Int = when (this) {
    AccessLevel.View -> 1
    AccessLevel.Edit -> 2
    AccessLevel.Host -> 3
}

fun EntryVerdict.code(): Int = when (this) {
    EntryVerdict.PendingCut -> 3
    EntryVerdict.Void -> 0
    EntryVerdict.CannotTell -> 1
    EntryVerdict.Counts -> 2
}

/** A compound key joins its parts with `|`; a collection that is not known is `none`. */
fun CollectionKey.encode() = "$collection|$key"

fun ItemKey.encode() = "${collection ?: "none"}|$item"

fun FieldKey.encode() = "${item.encode()}|${path.value}"

fun Shown.encode(): JsonArray {
    val parts = when (this) {
        Shown.Absent -> listOf("absent")
        is Shown.Deleted -> listOf("deleted", entry.toString())
        is Shown.Value -> listOf("value", entry.toString())
        is Shown.NotReceived -> listOf("not received", entry.toString())
    }
    return JsonArray(parts.map(::JsonPrimitive))
}

fun StatementAnswer.traceName(): String = when (this) {
    StatementAnswer.Take -> "take"
    StatementAnswer.Have -> "have"
    StatementAnswer.Keep -> "keep"
    StatementAnswer.Wait -> "wait"
    StatementAnswer.Refuse -> "refuse"
    StatementAnswer.Void -> "void"
}

fun EntryAnswer.traceName(): String = when (this) {
    EntryAnswer.Take -> "take"
    EntryAnswer.Have -> "have"
    EntryAnswer.Payload -> "payload"
    EntryAnswer.Refetch -> "refetch"
    EntryAnswer.Wait -> "wait"
    EntryAnswer.Refuse -> "refuse"
    EntryAnswer.Outside -> "outside"
    EntryAnswer.NoKey -> "nokey"
    EntryAnswer.Stopped -> "stopped"
}
