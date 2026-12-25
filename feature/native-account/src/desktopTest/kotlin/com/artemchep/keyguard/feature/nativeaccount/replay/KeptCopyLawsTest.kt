package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.HeaderRules
import com.artemchep.keyguard.feature.nativeaccount.keep.KeptCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.MergedCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.mergedCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.readCopy
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Check K1 to K6 and KD from `copies.klaws` for each merge in the `copies` suite and in
 * scripted histories with a `copy`. [CopyJudge] has already compared each merged copy
 * with the model during replay.
 */
class KeptCopyLawsTest {
    @Test
    fun `K1 - the merged copy does not depend on the order, a copy met twice or a set met again`() {
        forEachMerge { name, merge ->
            val copies = merge.copies
            val random = Random(copies.size)
            val k = random.nextInt(copies.size)
            val others = listOf(
                copies.reversed(),
                copies.shuffled(random),
                copies + copies.first(),
                copies.drop(k) + copies.take(k + 1),
            )
            others.forEach { assertEquals(merge.merged, mergedCopy(it), "$name: K1") }
        }
    }

    @Test
    fun `K1 - a header one copy holds unchecked and another checked reads the same in either order`() {
        var shared = 0
        forEachMerge { name, merge ->
            val copies = merge.copies.distinct()
            if (copies.size < 2) return@forEachMerge
            val first = copies.first()
            val others = copies.drop(1)
            val checkedElsewhere = others.flatMap { it.headers.values }
                .filter { it.signed }
                .map { it.id }
                .toSet()
            val unchecked = first.headers.mapValues { (id, header) ->
                if (id in checkedElsewhere) header.copy(signed = false) else header
            }
            if (unchecked == first.headers) return@forEachMerge
            shared += 1
            val variant = first.with(headers = unchecked)
            assertEquals(mergedCopy(listOf(variant) + others), mergedCopy(others + variant), "$name: K1, forms")
        }
        assertTrue(shared > 0, "some merge holds a header in two copies")
    }

    @Test
    fun `K2 - no current value of the merged copy is void under the statements of one of its copies`() {
        forEachMerge { name, merge ->
            val joined = merge.copies.flatMap { it.headers.values }.associateBy { it.id }
            for (copy in merge.copies) {
                val holdings = copy.asSeen(headers = joined, keptBeside = keptBeside(merge))
                val state = AccountState.of(holdings)
                // Every joined header is read, as the model reads them with its keys off: whether
                // one is void does not depend on whether it is whole.
                val rules = HeaderRules(holdings, state, KeyState.of(holdings, state))
                val insides = rules.insides(joined::get)
                for ((key, answer) in merge.merged.fields()) {
                    val now = answer ?: continue
                    val verdict = rules.verdict(joined.getValue(now), whole = true, insides)
                    assertTrue(verdict != EntryVerdict.Void, "$name: K2, ${key.encode()} is $now, void in a copy")
                }
            }
        }
    }

    @Test
    fun `K3 - every item and current value of a copy is in the merged copy, and nothing seen shows`() {
        forEachMerge { name, merge ->
            val merged = merge.merged
            for (copy in merge.copies) {
                val reading = readCopy(copy)
                assertTrue(merged.items.keys.containsAll(reading.items), "$name: K3, an item lost")
                for ((key, value) in reading.current) {
                    val answer = merged.items[key.item]?.fields?.get(key.path)
                    val beside = merged.beside[key]
                    val kept = answer != null && beside != null && (
                        value == answer.field.winner || value in answer.field.alsoThere ||
                            value in beside.withItem || value in beside.seen
                        )
                    assertTrue(kept, "$name: K3, the value $value of ${key.encode()} lost")
                }
            }
            for ((key, beside) in merged.beside) {
                val also = merged.items.getValue(key.item).fields.getValue(key.path).field.alsoThere
                val shown = also + beside.withItem + beside.ownLeftOut
                assertTrue(shown.none { it in beside.seen }, "$name: K3, ${key.encode()} shows a value it has seen")
            }
        }
    }

    @Test
    fun `K4 - each local loss stays fixed and the reading ignores device labels`() {
        forEachMerge { name, merge ->
            val other = Id.parseHex("ffffffff")
            val relabelled = merge.copies.mapIndexed { i, copy -> if (i == 0) copy else copy.with(device = other) }
            assertEquals(merge.merged, mergedCopy(relabelled), "$name: K4")
        }
        var copies = 0
        histories.forEach { (name, judge) ->
            judge.copies.forEachIndexed { i, fixed ->
                // Told of the copies the device fixed before, the copy holds what it holds alone.
                assertEquals(judge.fixedAlone[i], fixed.copy, "$name: K4, copy $i fixed beside the earlier ones")
                copies += 1
            }
        }
        assertEquals(COPIES, copies, "every copy of the kept-copy histories")
    }

    @Test
    fun `K5 - a copy reads at the end of its history as it read when it was fixed`() {
        var copies = 0
        histories.forEach { (name, judge) ->
            // The maps each copy was fixed from now hold what the device holds at the end.
            judge.refreshLive()
            judge.copies.forEachIndexed { i, fixed ->
                assertEquals(judge.readAtFix[i], readCopy(fixed.copy), "$name: K5, copy $i")
                copies += 1
            }
        }
        assertEquals(COPIES, copies, "every copy of the kept-copy histories")
    }

    @Test
    fun `K6 - no item is in the merged copy that no copy has`() {
        forEachMerge { name, merge ->
            val items = merge.copies.flatMap { readCopy(it).items }.toSet()
            assertTrue(items.containsAll(merge.merged.items.keys), "$name: K6")
        }
    }

    @Test
    fun `KD - the merged reading is that of one device that took every statement and header of the copies`() {
        histories.forEach { (name, judge) ->
            judge.merges.forEach { merge ->
                val device = oneDevice(merge.copies, judge.statementsInOrder)
                val answers = DeviceAnswers.of(device)
                assertEquals(answers.headers.verdicts, merge.merged.verdicts, "$name: KD, the verdicts")
                for ((key, now) in merge.merged.fields()) {
                    assertEquals(answers.fields.fields[key]?.winner, now, "$name: KD, ${key.encode()}")
                }
            }
        }
    }

    private fun forEachMerge(law: (String, MergeRecord) -> Unit) {
        var merges = 0
        histories.forEach { (name, judge) ->
            judge.merges.forEach {
                law(name, it)
                merges += 1
            }
        }
        assertEquals(MERGES, merges, "every merge of the kept-copy histories")
    }

    private fun keptBeside(merge: MergeRecord) = merge.copies
        .flatMap { it.statements.values + it.keptBeside.values }
        .filter { it.id in merge.merged.keptBeside }
        .associateBy { it.id }

    private companion object {
        /** The kept-copy histories' counts (`traces/index.json`). */
        const val COPIES = 23
        const val MERGES = 23

        /** Every kept-copy history, replayed once: its name and what [CopyJudge] fixed and merged. */
        val histories: List<Pair<String, CopyJudge>> by lazy {
            val root = System.getProperty(ModelReplayTest.TRACES_PROPERTY)?.let(::File)
                ?: fail("The system property '${ModelReplayTest.TRACES_PROPERTY}' does not name the traces' directory.")
            listOf("cex", "copies")
                .flatMap { suite ->
                    File(root, suite).listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
                        .map { "$suite/${it.name}" to it }
                }
                .filter { (_, file) -> file.readText().contains("\"ev\":\"copy\"") }
                .map { (name, file) ->
                    val trace = Json.parseToJsonElement(file.readText()).jsonObject
                    // Recorded, not compared: the laws judge them by themselves, and the replay
                    // compares them with the model (ModelReplayTest).
                    val replay = TraceReplay(name, trace, Tally(), judgeCopies = false)
                    replay.run()
                    name to replay.keptCopies
                }
        }
    }
}

/** Each field of the merged copy, with its current entry. */
private fun MergedCopy.fields(): Map<FieldKey, Id?> = items
    .flatMap { (item, answer) -> answer.fields.map { (path, field) -> FieldKey(item, path) to field.field.winner } }
    .toMap()

/** The copy's statements, with [headers] and [keptBeside] in place of its own. */
private fun KeptCopy.asSeen(
    headers: Map<Id, EntryHeader>,
    keptBeside: Map<Id, Statement>,
) = Holdings(
    account = account,
    person = person,
    device = device,
    statements = statements,
    keptBeside = keptBeside,
    headers = headers,
    payloads = payloads,
    erased = emptySet(),
    foundVoid = emptySet(),
)

/** [this] copy with [headers] and [device] in place of its own. */
private fun KeptCopy.with(
    headers: Map<Id, EntryHeader> = this.headers,
    device: Id? = this.device,
) = KeptCopy(account, person, device, collection, statements, keptBeside, headers, payloads, blobs)
