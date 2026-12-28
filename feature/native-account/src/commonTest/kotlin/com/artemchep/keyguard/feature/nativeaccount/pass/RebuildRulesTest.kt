package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import kotlin.test.Test
import kotlin.test.assertEquals

/** Only tests collect both phases as a single outcome. Visit successors before predecessors. */
internal fun collectRebuild(held: Holdings): Outcome {
    val statements = StatementsHeld.of(held)
    val rules = RebuildRules(statements)
    val facts = mutableMapOf<Id, HeaderFacts>()
    val headers = held.headers.values.reversed()
    for ((chain, entries) in headers.groupBy { it.chain }) {
        val walk = rules.chain(chain)
        entries.forEach { walk.add(it.id, it.prev, it.key, it.signed) }
        walk.finish(
            readableElsewhere = { id -> held.headers[id]?.let(rules::readable) == true },
            emitAll = { answer -> entries.forEach { facts[it.id] = answer } },
        ) { id, answer ->
            facts[id] = answer
        }
    }
    val items = headers.groupBy(statements::itemOf).mapValues { (item, entries) ->
        val decoded = entries.map { HeldHeader(it, facts.getValue(it.id)) }
        val payloads = entries.map { it.id }.filterTo(mutableSetOf(), held.payloads::contains)
        val expected = rules.answer(item, decoded, payloads) { facts[it]?.readable == true }
        val history = rules.itemHistory(item)
        val copy = rules.keptHistory()
        for (entry in entries) {
            val verdict = facts.getValue(entry.id).verdict
            history.add(entry.id, entry.chain, entry.change, verdict, entry.id in payloads)
            copy.add(entry.id, entry.chain, entry.change, verdict, entry.id in payloads)
        }
        val actual = history.finish { facts[it]?.readable == true }
        assertEquals(expected, actual)
        val verdicts = entries.mapNotNull { e -> facts.getValue(e.id).verdict?.let { e.id to it } }.toMap()
        assertEquals(rules.keptRow(entries, verdicts, payloads), copy.finish { error("A copy never asks") })
        actual
    }
    return Outcome(facts, items)
}

class RebuildRulesTest {
    @Test
    fun replacementLinksAcrossPagesKeepForksGapsAndLostDeviceHolds() = with(TestAccount()) {
        val a = deviceAdd(host)
        val b = deviceAdd(host)
        val collection = create()
        val item = id()
        val foreign = entry(a, collection, id())
        val missing = entry(a, collection, item)
        val root = entry(a, collection, item, prev = foreign)
        val left = entry(a, collection, item, root, setOf(root, foreign, missing))
        val right = entry(b, collection, item, replaces = setOf(root))
        val deletion = entry(b, collection, item, right, setOf(right)).let {
            it.copy(change = it.change.copy(set = setOf(FieldPath("note")), deleted = it.change.set))
        }
        val statements = listOf(a, b, collection.create)
        val headers = listOf(root, foreign, right, deletion, left)
        val held = holdings(host, a, statements, headers)
        val variants = listOf(
            held,
            held.copy(payloads = held.payloads - deletion.id - left.id),
            holdings(host, a, statements + deviceRemove(b, lost = true), headers),
            holdings(host, a, statements + deviceCut(b, mapOf(right.chain to setOf(id()))), headers),
            holdings(host, a, statements + purge(collection, item), headers),
            holdings(host, a, statements + collectionDelete(collection), headers),
        )
        for (variant in variants) {
            assertEquals(rebuild(variant), collectRebuild(variant))
            val reversed = variant.headers.values.reversed().associateBy { it.id }
            assertEquals(rebuild(variant), collectRebuild(variant.copy(headers = reversed)))
        }
    }

    @Test
    fun cachedFactsOnlySuppressEqualOutputs() = with(TestAccount()) {
        val device = deviceAdd(host)
        val collection = create()
        val root = entry(device, collection, id())
        val tip = entry(device, collection, id(), prev = root)
        val held = holdings(host, device, listOf(device, collection.create), listOf(tip, root))
        val expected = rebuild(held).headers
        val chain = RebuildRules(StatementsHeld.of(held)).chain(root.chain)
        chain.add(tip.id, tip.prev, tip.key, true, expected.getValue(tip.id))
        chain.add(root.id, null, root.key, true, HeaderFacts.Unread)
        val changed = mutableMapOf<Id, HeaderFacts>()
        chain.finish({ false }, { error("The tip is unchanged") }) { id, result -> changed[id] = result }
        assertEquals(expected - tip.id, changed)
    }

    @Test
    fun namedForeignStartsDependOnReadabilityAndOnlyAtTheStart() = with(TestAccount()) {
        val device = deviceAdd(host)
        val a = create()
        val b = create()
        val root = entry(device, a, id())
        val foreign = entry(device, b, id())
        val branch = entry(device, a, id(), prev = foreign)
        val outside = entry(device, a, id(), prev = root)
        val headers = listOf(root, foreign, branch, outside)
        val statements = listOf(device, a.create, b.create)
        fun checkCut(
            start: Id,
            readable: Boolean,
            expected: EntryVerdict,
        ) {
            val cut = deviceCut(device, mapOf(root.chain to setOf(start, root.id)))
            val held = holdings(
                host,
                device,
                statements + cut,
                headers.map {
                    if (!readable && it == foreign) it.copy(key = KeyRef.OfCollection(id())) else it
                },
            )
            val reversed = held.headers.entries.reversed().associate { it.toPair() }
            for (order in listOf(held, held.copy(headers = reversed))) {
                val rebuilt = collectRebuild(order)
                assertEquals(rebuild(order), rebuilt)
                assertEquals(expected, rebuilt.headers.getValue(outside.id).verdict)
                assertEquals(EntryVerdict.Counts, rebuilt.headers.getValue(root.id).verdict)
                assertEquals(false, rebuilt.headers.getValue(branch.id).whole)
            }
        }
        checkCut(foreign.id, true, EntryVerdict.Void)
        checkCut(foreign.id, false, EntryVerdict.CannotTell)
        checkCut(branch.id, true, EntryVerdict.CannotTell)
    }

    @Test
    fun invalidRootsGapsOverlappingCutsAndPrivateParts() = with(TestAccount()) {
        val device = deviceAdd(host)
        val collection = create()
        val root = entry(device, collection, id()).copy(signed = false)
        val broken = entry(device, collection, id(), prev = root)
        val gap = entry(device, collection, id()).copy(prev = id())
        val tip = entry(device, collection, id(), prev = gap)
        val personal = entry(device, host, KeyRef.OfPrivatePart(host), id())
        val first = deviceCut(device, mapOf(root.chain to setOf(tip.id)))
        val second = deviceCut(device, mapOf(root.chain to setOf(gap.id, id())))
        val held = holdings(
            host,
            device,
            listOf(device, collection.create, first, second),
            listOf(root, broken, gap, tip, personal),
        )
        val actual = collectRebuild(held)
        assertEquals(rebuild(held), actual)
        assertEquals(true, actual.headers.getValue(root.id).whole)
        assertEquals(false, actual.headers.getValue(broken.id).whole)
        assertEquals(EntryVerdict.Counts, actual.headers.getValue(personal.id).verdict)
    }
}
