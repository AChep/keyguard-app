package com.artemchep.keyguard.feature.nativeaccount.replay

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One part of a snapshot: a set, a map, or a single value. */
sealed interface Part {
    data class Values(val values: Set<String>) : Part

    data class Entries(val entries: Map<String, JsonElement>) : Part

    data class Single(val value: JsonElement) : Part
}

typealias Snapshot = Map<String, Part>

/**
 * Parts not compared here: `early` is a record the model reads only under a break, and this
 * module does not keep it. `waits`, `items` and `took` are the mailbox's state, of which the
 * module keeps no record: [MailboxStateJudge] judges `waits` and `items` by what `give`
 * answers, and `took` is the model's record of its drain.
 */
private val NOT_COMPARED = setOf("early", "waits", "items", "took")

/** [snapshot] after [delta] (export.py, `apply`). */
fun applyDelta(
    snapshot: Snapshot,
    delta: JsonObject,
): Snapshot {
    val out = snapshot.toMutableMap()
    for ((name, change) in delta) {
        val parts = change.jsonObject
        val old = out[name]
        val added = parts["+"]
        val removed = parts["-"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty().toSet()
        out[name] = when {
            "=" in parts -> Part.Single(parts.getValue("="))

            added is JsonObject || old is Part.Entries ->
                Part.Entries((old as? Part.Entries)?.entries.orEmpty() + (added as? JsonObject).orEmpty() - removed)

            else -> {
                val values = added?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                Part.Values((old as? Part.Values)?.values.orEmpty() + values - removed)
            }
        }
    }
    return out
}

/** The first difference between [computed] and [expected], or null. A part never given is empty. */
fun difference(
    computed: Snapshot,
    expected: Snapshot,
): String? {
    val ours = computed.normalized()
    val theirs = expected.normalized()
    val differing = (ours.keys + theirs.keys).sorted().filter { ours[it] != theirs[it] }
    val name = differing.firstOrNull() ?: return null
    return "part '$name' (of ${differing.size} differing: ${differing.take(6)}): " +
        describe(ours[name], theirs[name])
}

private fun Snapshot.normalized(): Snapshot = filter { (name, part) ->
    name !in NOT_COMPARED && when (part) {
        is Part.Values -> part.values.isNotEmpty()
        is Part.Entries -> part.entries.isNotEmpty()
        is Part.Single -> part.value !is JsonNull
    }
}

private fun describe(
    computed: Part?,
    expected: Part?,
): String = when (computed ?: expected) {
    is Part.Values -> {
        val a = (computed as? Part.Values)?.values.orEmpty()
        val b = (expected as? Part.Values)?.values.orEmpty()
        "only computed ${(a - b).sorted().take(5)}, only expected ${(b - a).sorted().take(5)}"
    }

    is Part.Entries -> {
        val a = (computed as? Part.Entries)?.entries.orEmpty()
        val b = (expected as? Part.Entries)?.entries.orEmpty()
        (a.keys + b.keys).sorted().filter { a[it] != b[it] }.take(3)
            .joinToString("; ") { "$it: computed ${a[it]}, expected ${b[it]}" }
    }

    is Part.Single, null ->
        "computed ${(computed as? Part.Single)?.value}, expected ${(expected as? Part.Single)?.value}"
}

private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()
