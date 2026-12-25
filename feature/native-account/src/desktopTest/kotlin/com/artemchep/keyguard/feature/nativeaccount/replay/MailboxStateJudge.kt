package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.missingRemovals
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.give.takingDifference
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Judges the mailbox's state of a device (`mail.MailRun`) by
 * what the module's taking of an item answers.
 *
 * - `items`: each item that waits, with the removals it names that the device neither holds
 *   nor found void. Which items still wait is the model's record of its drain, and is taken from
 *   the trace; what each waits for must be `give.missingRemovals` of the removals the item named
 *   when it was left, by what the device holds, after every event. And once an item of entries
 *   arrived, one that names a removal the device lacks must wait.
 * - `waits`: the statements left in an item that wait for their signer's `personAdd`. Once an
 *   item arrived and what it brought was taken, each must be one that `give.takeStatements`
 *   leaves waiting, and each statement of the item that it leaves waiting must be among them.
 *   Between arrivals the model takes them again only at its next drain, so they are judged there.
 * - `took`, what the device took of each item, is the model's record of its drain: no device
 *   keeps it (the app keeps what waits with its giver), and it is not compared.
 */
class MailboxStateJudge(
    private val world: TraceWorld,
    private val tally: Tally,
    private val fail: (String) -> Nothing,
) {
    /** What each item holds of statements, and the removals it named, by the trace's number of the item. */
    private class Left(
        val statements: List<Id>,
        val names: Map<Id, List<Id>>,
    )

    private val left = HashMap<Int, Left>()

    fun left(event: JsonObject) {
        val names = event.getValue("names").jsonArray
            .map { pair -> pair.jsonArray.map { traceId(it.jsonPrimitive.content) } }
            .groupBy({ it[0] }, { it[1] })
        val statements = listOfNotNull(event.idOrNull("s")) + event.ids("kv")
        left[event.int("item")] = Left(statements, names)
    }

    /**
     * After an event, for a device compared with [expected]: what each item that waits waits for.
     */
    fun compare(
        handle: Int,
        device: ReplayedDevice,
        expected: Snapshot,
    ) {
        val items = (expected["items"] as? Part.Entries)?.entries.orEmpty()
        if (items.isEmpty()) return
        val questions = MemoryGiveQuestions.of(device.holdings, device.answers)
        for ((item, value) in items) {
            val names = left[item.toInt()]?.names ?: fail("device $handle waits for item $item, which was not left")
            val computed = encode(missingRemovals(questions, names))
            val trace = (value as JsonArray).map { it.jsonPrimitive.content }.sorted()
            if (computed != trace) fail("device $handle, item $item waits for $computed by give, $trace in the trace")
            tally.judged("mailbox state, items: what an item waits for, by give.missingRemovals")
        }
    }

    /**
     * Item [item] arrived at device [handle], and what it brought was taken: what waits now.
     * [read] is whether the format read the item ([BundleJudge.read]): the model takes one it
     * does not read, and that is counted apart.
     */
    fun arrived(
        handle: Int,
        item: Int,
        expected: Snapshot,
        read: Boolean?,
    ) {
        val device = world.device(handle)
        val held = device.holdings
        val questions = MemoryGiveQuestions.of(held, device.answers)
        val waits = (expected["waits"] as? Part.Values)?.values.orEmpty().map(::traceId).toSet()
        val it = left[item] ?: fail("item $item arrived, which was not left")
        val offered = (waits + it.statements).filter { it !in held.statements && it !in held.keptBeside }
        val statements = offered.map(world.statements::getValue)
        takingDifference(questions, statements)?.let {
            fail("device $handle after item $item, against takeStatements before: $it")
        }
        val waiting = takeStatements(questions, statements).waiting.map { it.id }.toSet()
        val ofItem = it.statements.filter { it in waiting }.toSet()
        if (waits != waiting.intersect(waits) || !waits.containsAll(ofItem)) {
            fail("device $handle after item $item: waits ${waits.sorted()} in the trace, by give ${waiting.sorted()}")
        }
        val unread = if (read == false) ", of an item the format does not read" else ""
        tally.judged("mailbox state, waits: after an item arrived, give.takeStatements leaves them waiting$unread")
        if (it.names.isEmpty()) return
        val items = (expected["items"] as? Part.Entries)?.entries.orEmpty()
        if (missingRemovals(questions, it.names).isNotEmpty() && item.toString() !in items) {
            fail("device $handle: item $item names a removal it lacks, and does not wait")
        }
        tally.judged("mailbox state, items: an arrived item that names a removal the device lacks waits$unread")
    }

    private fun encode(missing: Map<Id, List<Id>>): List<String> =
        missing.flatMap { (signer, ids) -> ids.map { "$signer|$it" } }.sorted()
}
