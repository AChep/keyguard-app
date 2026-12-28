package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.item.heldItems
import com.artemchep.keyguard.feature.nativeaccount.item.shown
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRow
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRules
import com.artemchep.keyguard.feature.nativeaccount.keep.erase
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.FieldAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.MemoryQuestions
import com.artemchep.keyguard.feature.nativeaccount.pass.Outcome
import com.artemchep.keyguard.feature.nativeaccount.pass.PassChange
import com.artemchep.keyguard.feature.nativeaccount.pass.collectRebuild
import com.artemchep.keyguard.feature.nativeaccount.pass.pass
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild

/** What a pass kept that the definition does not give. */
class PassMismatch(message: String) : AssertionError(message)

/** What the checks of one suite did. */
class PassCount {
    val judged = sortedMapOf<String, Int>()
    val rows = sortedMapOf<ErasingRow, Int>()
    var facts = 0L

    fun judged(how: String) {
        judged[how] = (judged[how] ?: 0) + 1
    }

    fun report(
        suite: String,
        millis: Long,
    ): String = buildString {
        appendLine("${head(suite)}, $millis ms")
        judged.forEach { (how, count) -> appendLine("  %7d  %s".format(count, how)) }
        rows.forEach { (row, count) -> appendLine("  %7d  payloads found due by row %s".format(count, row)) }
    }

    /** Every count, one line each, as [PASS_COUNTS] has them for a suite. */
    fun counts(suite: String): String = buildString {
        appendLine(head(suite))
        judged.forEach { (how, count) -> appendLine("$count $how") }
        rows.forEach { (row, count) -> appendLine("$count payloads found due by row $row") }
    }

    private fun head(suite: String): String {
        val passes = judged.filterKeys { it.startsWith("pass") }.values.sum()
        val rebuilds = judged.filterKeys { it.startsWith("rebuild") }.values.sum()
        return "suite $suite: $passes device events by a pass, $rebuilds by a rebuild, $facts facts compared"
    }
}

/**
 * The facts and item answers an app keeps for each device of one trace, kept by [pass] and
 * [rebuild] only. After each event, for every device whose holdings changed, it works out
 * the change, runs a pass where a pass handles it and a rebuild where not, and compares what
 * it keeps with [DeviceAnswers.of] of the holdings after: every header's facts, and for every
 * item it keeps or the definition has, each field, what it shows, what the item lacks, and
 * the erasure rules for every held payload. Rows 1 and 4 must give what [erase] does.
 */
class KeptByPasses(
    private val name: String,
    private val count: PassCount,
) {
    private val devices = mutableMapOf<Int, KeptDevice>()

    fun afterEvent(
        event: Int,
        holdings: Map<Int, Holdings>,
    ) {
        for ((handle, now) in holdings.toSortedMap()) {
            val kept = devices[handle]
            if (kept != null && kept.holdings === now) continue
            val judged = kept?.let { judge(it, now) } ?: fresh(now, "rebuild: a new device")
            devices[handle] = judged
            compare(judged, "$name, event $event, device $handle")
        }
    }

    private fun judge(
        kept: KeptDevice,
        now: Holdings,
    ): KeptDevice {
        val why = whyRebuild(kept.holdings, now) ?: return passOver(kept, now)
        return fresh(now, "rebuild: $why")
    }

    private fun passOver(
        kept: KeptDevice,
        now: Holdings,
    ): KeptDevice {
        val change = PassChange(
            headers = now.headers.keys - kept.holdings.headers.keys,
            payloads = now.payloads - kept.holdings.payloads,
            erased = kept.holdings.payloads - now.payloads,
        )
        count.judged(
            when {
                change.headers.isNotEmpty() -> "pass: headers arrived"
                change.payloads.isNotEmpty() -> "pass: payloads arrived"
                change.erased.isNotEmpty() -> "pass: payloads erased"
                else -> "pass: nothing a pass reads changed"
            },
        )
        val outcome = pass(MemoryQuestions(now, kept.facts), change)
        return KeptDevice(now, kept.facts + outcome.headers, kept.items + outcome.items)
    }

    private fun fresh(
        now: Holdings,
        why: String,
    ): KeptDevice {
        count.judged(why)
        val outcome: Outcome = rebuild(now)
        return KeptDevice(now, outcome.headers, outcome.items)
    }

    private fun compare(
        kept: KeptDevice,
        where: String,
    ) {
        val holdings = kept.holdings
        val answers = DeviceAnswers.of(holdings)
        compareHeaders(kept, answers, where)
        compareItems(kept, answers, where)
        comparePayloads(kept, answers, where)
        val streamed = collectRebuild(holdings)
        if (streamed.headers != kept.facts || streamed.items != kept.items) {
            mismatch(where, "The chain and item rebuild differs from the checked pass.")
        }
    }

    private fun compareHeaders(
        kept: KeptDevice,
        answers: DeviceAnswers,
        where: String,
    ) {
        val verdicts = answers.headers
        val extra = kept.facts.keys - kept.holdings.headers.keys
        if (extra.isNotEmpty()) mismatch(where, "facts of headers it does not hold: ${extra.sorted().take(3)}")
        for (id in kept.holdings.headers.keys.sorted()) {
            val expected = verdicts.verdicts[id]
                ?.let { HeaderFacts(readable = true, whole = id in verdicts.whole, verdict = it) }
                ?: HeaderFacts.Unread
            if (kept.facts[id] != expected) mismatch(where, "header $id: kept ${kept.facts[id]}, expected $expected")
        }
        count.facts += kept.holdings.headers.size
    }

    private fun compareItems(
        kept: KeptDevice,
        answers: DeviceAnswers,
        where: String,
    ) {
        val fields = answers.fields
        val expected = fields.fields.entries.groupBy({ it.key.item }) { (key, field) ->
            key.path to FieldAnswer(field, shown(key, fields, answers.state.purged, kept.holdings))
        }
        val items = (kept.items.keys + expected.keys + fields.lacking.keys).sortedBy { it.encode() }
        for (item in items) {
            val keptFields = kept.items[item]?.fields.orEmpty()
            val expectedFields = expected[item].orEmpty().toMap()
            for (path in (keptFields.keys + expectedFields.keys).sortedBy { it.value }) {
                if (keptFields[path] != expectedFields[path]) {
                    val field = "item ${item.encode()}, field ${path.value}"
                    mismatch(where, "$field: kept ${keptFields[path]}, expected ${expectedFields[path]}")
                }
            }
            val keptLacking = kept.items[item]?.lacking.orEmpty()
            val expectedLacking = fields.lacking[item].orEmpty()
            if (keptLacking != expectedLacking) {
                val lacks = "kept ${keptLacking.sorted()}, expected ${expectedLacking.sorted()}"
                mismatch(where, "item ${item.encode()} lacks: $lacks")
            }
            count.facts += expectedFields.size + 1
        }
    }

    /** The erasure rules for every held payload, by the holdings, and rows 1 and 4 against [erase]. */
    private fun comparePayloads(
        kept: KeptDevice,
        answers: DeviceAnswers,
        where: String,
    ) {
        val holdings = kept.holdings
        val rules = ErasingRules(holdings, answers.state, answers.headers.cutOffs)
        val expected = heldItems(holdings, answers.headers, answers.fields).values
            .flatMap { item -> rules.rows(item).toList() }
            .toMap()
        val keptRows = kept.items.values.flatMap { it.payloads.entries }.associate { it.key to it.value }
        for (id in (keptRows.keys + expected.keys).sorted()) {
            if (keptRows[id] != expected[id]) {
                mismatch(where, "payload $id is due by: kept ${keptRows[id]}, expected ${expected[id]}")
            }
        }
        val atOnce = keptRows.filterValues { rows -> rows.any(ROWS_AT_ONCE::contains) }.keys
        val erased = erase(holdings, answers.state, answers.headers, answers.fields).answer
        if (atOnce != erased) {
            mismatch(where, "rows 1 and 4 make due ${atOnce.sorted()}, erasing at once takes ${erased.sorted()}")
        }
        keptRows.values.flatten().forEach { count.rows[it] = (count.rows[it] ?: 0) + 1 }
        count.facts += expected.size + 1
    }

    private fun mismatch(
        where: String,
        what: String,
    ): Nothing = throw PassMismatch("$where: $what")
}

/** The rows the model erases by at once, which [erase] ports. */
private val ROWS_AT_ONCE = setOf(ErasingRow.Replaced, ErasingRow.CollectionDeleted)

/** One device as an app keeps it: what it held at the last pass, its headers' facts, its items' answers. */
private class KeptDevice(
    val holdings: Holdings,
    val facts: Map<Id, HeaderFacts>,
    val items: Map<ItemKey, ItemAnswer>,
)

/**
 * Why a pass does not handle the change from [before] to [after], or null where it does:
 * headers and payloads that arrived, and payloads erased.
 */
private fun whyRebuild(
    before: Holdings,
    after: Holdings,
): String? = when {
    before.account != after.account || before.person != after.person || before.device != after.device ->
        "the device itself changed"

    before.statements != after.statements -> "statements taken or dropped"

    before.keptBeside != after.keptBeside -> "statements kept beside a header"

    before.headers.any { (id, header) -> after.headers[id] != header } -> "a header went or changed"

    (before.payloads - after.payloads).any { it !in after.erased } -> "a payload went, not erased"

    else -> null
}
