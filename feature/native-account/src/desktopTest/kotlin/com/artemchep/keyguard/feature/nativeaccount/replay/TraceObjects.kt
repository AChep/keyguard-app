package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

// Builds the typed values from the `o` part of a trace's `obj` and `amend` events.
// The `m` part is the model's own and is never read.

/** The key an entry's `gen` names: a key's id, or `-` and a person's id for that person's private part. */
fun traceKey(text: String): KeyRef = if (text.startsWith("-")) {
    KeyRef.OfPrivatePart(traceId(text.removePrefix("-")))
} else {
    KeyRef.OfCollection(traceId(text))
}

/** The common fields are also checked for the trace’s synthetic future kind. */
fun statementBase(
    id: Id,
    o: JsonObject,
): StatementBase {
    // A genesis makes its own person: its `by` is itself.
    val by = if (o.string("kind") == "genesis") id else o.id("by")
    return StatementBase(
        id = id,
        by = by,
        n = o.string("n").toULong(),
        prev = o.ids("prev"),
        personSigned = o.signedBy("sig", "P", by),
    )
}

fun decodeStatement(
    base: StatementBase,
    fields: JsonObject,
): Statement = STATEMENT_KINDS.getValue(fields.string("kind"))(base, fields)

private val STATEMENT_KINDS: Map<String, (StatementBase, JsonObject) -> Statement> = mapOf(
    "genesis" to { base, o -> Genesis(base, accountType(o.string("type")), version = 1uL) },
    "settings" to { base, _ -> Settings(base, version = 1uL) },
    "personAdd" to { base, _ -> PersonAdd(base) },
    "personRemove" to { base, o -> PersonRemove(base, o.id("person"), o.ids("last"), o.cuts(), o.keys()) },
    "rename" to { base, _ -> Rename(base) },
    "create" to { base, o -> Create(base, o.keys()) },
    "grant" to { base, o -> Grant(base, o.id("col"), o.id("person"), grantLevel(o.string("level")), o.keys()) },
    "revoke" to { base, o -> Revoke(base, o.id("grant"), o.cuts(), o.keys()) },
    "rekey" to { base, o -> Rekey(base, o.keys()) },
    "purge" to { base, o -> Purge(base, o.id("col"), o.ids("items")) },
    "collectionDelete" to { base, o -> CollectionDelete(base, o.id("col")) },
    "deviceAdd" to { base, o -> DeviceAdd(base, o.signedBy("cosig", "D", base.id), null, null, null) },
    "deviceRemove" to { base, o -> DeviceRemove(base, o.id("device"), o.flag("lost")) },
    "deviceCut" to { base, o -> DeviceCut(base, o.id("device"), o.cuts()) },
)

/** The header [id], from its fields [o]. */
fun decodeEntry(
    id: Id,
    o: JsonObject,
): EntryHeader = EntryHeader(
    id = id,
    device = o.id("dev"),
    auth = o.id("auth"),
    prev = o.idOrNull("prev"),
    key = traceKey(o.string("gen")),
    signed = o.signedBy("sig", "D", o.id("dev")),
    change = Change(
        item = o.id("item"),
        time = traceTime(o.string("time")),
        set = o.paths("set"),
        deleted = o.paths("dele"),
        replaces = o.ids("replaces"),
    ),
)

/**
 * A time of the model as the format's unsigned time. The model's clocks may stand before 1970,
 * so its times can be negative; shifting them by 2⁶³ keeps their order, which is all a rule
 * reads of a time.
 */
private fun traceTime(text: String): ULong = (text.toLong() xor Long.MIN_VALUE).toULong()

fun accountType(text: String): AccountType = when (text) {
    "private" -> AccountType.Private
    "shareable" -> AccountType.Shareable
    else -> error("Unknown account type '$text'")
}

private fun grantLevel(text: String): GrantLevel = when (text) {
    "view" -> GrantLevel.View
    "edit" -> GrantLevel.Edit
    else -> error("Unknown grant level '$text'")
}

/** `cuts`: `[[dev, auth, [entry, …]], …]`, each cut-off on its own. */
private fun JsonObject.cuts(): Map<ChainId, List<Set<Id>>> = get("cuts")?.jsonArray.orEmpty()
    .map { cut ->
        val (device, auth, named) = cut.jsonArray
        ChainId(traceId(device.jsonPrimitive.content), traceId(auth.jsonPrimitive.content)) to idSet(named)
    }
    .groupBy({ it.first }, { it.second })

/** `kn`: `[[collection, key, [after, …]], …]`, and `kb`: `[[person, [key, …]], …]`, in order. */
private fun JsonObject.keys(): KeysPart = KeysPart(
    declarations = get("kn")?.jsonArray.orEmpty().map { declaration ->
        val (collection, key, after) = declaration.jsonArray
        KeyDeclaration(traceId(collection.jsonPrimitive.content), traceId(key.jsonPrimitive.content), idSet(after))
    },
    boxes = get("kb")?.jsonArray.orEmpty().map { box ->
        val (person, keys) = box.jsonArray
        Keybox(traceId(person.jsonPrimitive.content), idSet(keys))
    },
)

private fun JsonObject.paths(key: String): Set<FieldPath> =
    get(key)?.jsonArray?.map { FieldPath(it.jsonPrimitive.content) }?.toSet().orEmpty()

/** A trace can name a different key. Both its kind and its holder must match. */
private fun JsonObject.signedBy(
    key: String,
    kind: String,
    holder: Id,
): Boolean {
    val pair = present(key)?.jsonArray ?: return false
    val signer = pair[0].jsonPrimitive.content
    check(signer == "P" || signer == "D") { "Unknown signer '$signer'" }
    val id = traceId(pair[1].jsonPrimitive.content)
    return signer == kind && id == holder
}
