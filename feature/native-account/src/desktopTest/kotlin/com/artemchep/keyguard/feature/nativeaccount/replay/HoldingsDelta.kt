package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The holdings part of a snapshot delta, for a change the rules do not decide: what a direct
 * change or a write sets. `early` is the model's record, read only under a break, which the
 * module does not keep. `contacts` and `var` exist only under a reading or a break no trace
 * has: a delta that fills them fails.
 */
class HoldingsDelta(
    private val delta: JsonObject,
    private val statements: Map<Id, Statement>,
    private val entries: Map<Id, EntryHeader>,
) {
    init {
        for (part in listOf("contacts", "var")) {
            check(delta[part]?.jsonObject?.get("+") == null) { "The trace fills '$part', which only a break has." }
        }
    }

    /** `bad`, if the delta sets it. */
    val modified: Boolean? = delta["bad"]?.jsonObject?.getValue("=")?.jsonPrimitive?.boolean

    fun applyTo(holdings: Holdings): Holdings = holdings.copy(
        person = single("person")?.let(::traceId) ?: holdings.person,
        device = if ("id" in delta) single("id")?.let(::traceId) else holdings.device,
        statements = objects("st", holdings.statements, statements),
        keptBeside = objects("kept", holdings.keptBeside, statements),
        headers = objects("hd", holdings.headers, entries),
        payloads = holdings.payloads + added("pl") - removed("pl"),
        erased = holdings.erased + added("erased") - removed("erased"),
        foundVoid = holdings.foundVoid + added("voided") - removed("voided"),
    )

    /** `tip`, the writer's record. */
    fun applyToChainEnds(chainEnds: Map<String, String>): Map<String, String> {
        val change = delta["tip"]?.jsonObject ?: return chainEnds
        val added = change["+"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
        val removed = change["-"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        return chainEnds + added - removed.toSet()
    }

    private fun single(part: String): String? =
        delta[part]?.jsonObject?.getValue("=")?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun added(part: String): Set<Id> = idSet(delta[part]?.jsonObject?.get("+"))

    private fun removed(part: String): Set<Id> = idSet(delta[part]?.jsonObject?.get("-"))

    private fun <T> objects(
        part: String,
        held: Map<Id, T>,
        world: Map<Id, T>,
    ): Map<Id, T> = held + added(part).associateWith(world::getValue) - removed(part)
}
