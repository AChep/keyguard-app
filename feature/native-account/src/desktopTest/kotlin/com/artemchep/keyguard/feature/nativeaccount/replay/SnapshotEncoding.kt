package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderVerdicts
import com.artemchep.keyguard.feature.nativeaccount.item.shown
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// What a replayed device holds and answers, in the trace's form (export.py, `full`).

fun encodeSnapshot(device: ReplayedDevice): Snapshot =
    encodeHoldings(device) + encodeAnswers(device.holdings, device.answers)

private fun encodeHoldings(device: ReplayedDevice): Snapshot {
    val holdings = device.holdings
    return mapOf(
        "st" to values(holdings.statements.keys),
        "hd" to values(holdings.headers.keys),
        "pl" to values(holdings.payloads),
        "erased" to values(holdings.erased),
        "kept" to values(holdings.keptBeside.keys),
        "voided" to values(holdings.foundVoid),
        "tip" to Part.Entries(device.chainEnds.mapValues { JsonPrimitive(it.value) }),
        "id" to Part.Single(JsonPrimitive(holdings.device?.toString())),
        "person" to Part.Single(JsonPrimitive(holdings.person.toString())),
        "bad" to Part.Single(JsonPrimitive(device.modified)),
    )
}

private fun encodeAnswers(
    holdings: Holdings,
    answers: DeviceAnswers,
): Snapshot = encodeState(answers.state) + encodeKeys(answers.keys) + encodeHeaders(answers.headers) +
    encodeFields(holdings, answers) +
    ("stopped" to Part.Single(JsonPrimitive(!answers.state.isActive(holdings.device))))

private fun encodeState(state: AccountState): Snapshot = mapOf(
    "cnt" to values(state.counting.keys),
    "people" to entries(state.people) { JsonPrimitive(it) },
    "devs" to entries(state.devices) {
        JsonArray(listOf(JsonPrimitive(it.person.toString()), JsonPrimitive(it.active)))
    },
    "access" to Part.Entries(
        state.access.entries.associate { (key, level) ->
            "${key.person}|${key.collection}" to JsonPrimitive(level.code())
        },
    ),
    "colls" to values(state.collections),
    "created" to values(state.created),
    "deleted" to values(state.deleted),
    "revoked" to values(state.revoked),
    "purged" to Part.Values(state.purged.map { it.encode() }.toSet()),
)

private fun encodeKeys(keys: KeyState): Snapshot = mapOf(
    "keys" to Part.Values(keys.declaredBy.keys.map { it.encode() }.toSet()),
    "kafter" to Part.Entries(keys.after.entries.associate { (key, after) -> key.encode() to ids(after) }),
    "kdecl" to Part.Entries(keys.declaredBy.entries.associate { (key, by) -> key.encode() to ids(by) }),
    "sealed" to Part.Entries(
        keys.sealedTo.entries
            .filter { it.value.isNotEmpty() }
            .associate { (key, people) -> key.toString() to ids(people) },
    ),
    "held" to Part.Values(keys.held.map { it.encode() }.toSet()),
    "closed" to Part.Values(keys.closed.map { it.encode() }.toSet()),
    "okeys" to Part.Values(setOfNotNull(keys.privatePart?.let { "$it|-$it" })),
)

private fun encodeHeaders(headers: HeaderVerdicts): Snapshot = mapOf(
    "est" to entries(headers.verdicts) { JsonPrimitive(it.code()) },
    "unread" to values(headers.unread),
    "whole" to values(headers.whole),
    "fails" to values(headers.failing),
)

private fun encodeFields(
    holdings: Holdings,
    answers: DeviceAnswers,
): Snapshot = mapOf(
    "lack" to Part.Entries(
        answers.fields.lacking.entries.associate { (item, lacks) -> item.encode() to ids(lacks) },
    ),
    "fields" to Part.Entries(
        answers.fields.fields.entries.associate { (key, field) ->
            val shown = shown(key, answers.fields, answers.state.purged, holdings)
            key.encode() to JsonObject(
                mapOf(
                    "w" to JsonPrimitive(field.winner?.toString()),
                    "also" to ids(field.alsoThere),
                    "shown" to shown.encode(),
                    "names" to ids(field.names),
                ),
            )
        },
    ),
)
