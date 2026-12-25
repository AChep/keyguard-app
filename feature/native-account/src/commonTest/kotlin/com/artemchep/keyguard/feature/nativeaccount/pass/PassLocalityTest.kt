package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRow
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.write.ChangeRequest
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlan
import com.artemchep.keyguard.feature.nativeaccount.write.planChange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.measureTimedValue

/** A pass reads what one change calls for, not the account. */
class PassLocalityTest {
    private val account = TestAccount()
    private val device = account.deviceAdd(account.host)
    private val collection = account.create()

    @Test
    fun `one more entry of an item reads that item and not the chain`() {
        val built = oneChain(items = 200, entries = 2_000)
        val item = built.items[7]
        val next = built.nextEntry(item)
        val after = built.holdings.withEntry(next)
        val store = MemoryQuestions(after, rebuild(built.holdings).headers)

        val outcome = pass(store, PassChange(headers = setOf(next.id), payloads = setOf(next.id)))

        // The new entry and the one before it in the chain, then the item: its 10 entries and the new one.
        val itemSize = 2_000 / 200 + 1
        println("A pass for one entry of 2,000 read ${store.headersRead} headers; the item has $itemSize.")
        assertTrue(store.headersRead <= itemSize + 2, "A pass read ${store.headersRead} headers.")
        val key = ItemKey(collection.id, item)
        val whole = rebuild(after)
        assertEquals(mapOf(next.id to whole.headers.getValue(next.id)), outcome.headers)
        assertEquals(mapOf(key to whole.items.getValue(key)), outcome.items)
        val replaced = built.lastOf.getValue(item)
        assertEquals(setOf(ErasingRow.Replaced), outcome.items.getValue(key).payloads[replaced.id])
    }

    @Test
    fun `point reads check each winning setter once even when it is missing`() {
        val built = oneChain(items = 1, entries = 30)
        val key = ItemKey(collection.id, built.items.single())
        val other = account.deviceAdd(account.host)
        val winner = account.entry(
            other,
            collection.id,
            built.last.key,
            key.item,
            set = setOf(TestAccount.FIELD, "notes"),
        )
        val both = built.holdings.withEntry(winner).copy(
            statements = built.holdings.statements + (other.id to other),
        )
        val path = FieldPath(TestAccount.FIELD)
        for (held in listOf(both, both.copy(payloads = both.payloads - winner.id))) {
            val whole = rebuild(held)
            val questions = CountingQuestions(held, whole)
            val fields = answerItem(questions, key).fields
            assertEquals(whole.items.getValue(key).fields, fields)
            assertEquals(setOf(built.last.id), fields.getValue(path).field.alsoThere)
            val shown = if (winner.id in held.payloads) Shown.Value(winner.id) else Shown.NotReceived(winner.id)
            assertEquals(shown, fields.getValue(path).shown)
            assertEquals(listOf(winner.id), questions.payloadReads)
        }
    }

    @Test
    fun `write planning names conflicts without checking payloads`() {
        val built = oneChain(items = 1, entries = 5)
        val item = built.items.single()
        val next = account.entry(device, collection, item, prev = built.last)
        val held = built.holdings.withEntry(next)
        val questions = CountingQuestions(held, rebuild(held))
        val request = ChangeRequest(
            WritePlace.Collection(collection.id),
            item,
            100uL,
            listOf(FieldPath(TestAccount.FIELD)),
            emptyList(),
        )
        val planned = assertIs<WritePlan.Planned>(planChange(questions, request) { next.id })
        assertEquals(listOf(next.id, built.last.id), planned.change.paths.single().names)
        assertTrue(questions.payloadReads.isEmpty())
    }

    @Test
    fun `deleted and purged fields need no payload reads`() {
        val built = oneChain(items = 1, entries = 5)
        val key = ItemKey(collection.id, built.items.single())
        val next = built.nextEntry(key.item)
        val deleted = next.copy(change = next.change.copy(set = emptySet(), deleted = next.change.set))
        val held = built.holdings.withEntry(deleted)
        val purge = account.purge(collection, key.item)
        for (state in listOf(held, held.copy(statements = held.statements + (purge.id to purge)))) {
            val whole = rebuild(state)
            val questions = CountingQuestions(state, whole)
            val fields = answerItem(questions, key).fields
            assertEquals(whole.items.getValue(key).fields, fields)
            if (purge.id in state.statements) {
                assertTrue(fields.isEmpty())
            } else {
                assertEquals(Shown.Deleted(deleted.id), fields.values.single().shown)
            }
            assertTrue(questions.payloadReads.isEmpty())
        }
    }

    private class CountingQuestions(
        held: Holdings,
        whole: Outcome,
        private val delegate: Questions = MemoryQuestions(held, whole.headers),
    ) : Questions by delegate {
        val payloadReads = mutableListOf<Id>()

        override fun payload(entry: Id): PayloadState {
            payloadReads += entry
            return delegate.payload(entry)
        }
    }

    @Test
    fun `how long a rebuild and a pass take`() {
        val built = oneChain(items = 2_000, entries = 40_000)
        val (outcome, rebuildTime) = measureTimedValue { rebuild(built.holdings) }
        val next = built.nextEntry(built.items.first())
        val store = MemoryQuestions(built.holdings.withEntry(next), outcome.headers)
        val (passed, passTime) = measureTimedValue {
            pass(store, PassChange(headers = setOf(next.id), payloads = setOf(next.id)))
        }
        println(
            "2,000 items and 40,000 entries, in memory: a rebuild took ${rebuildTime.inWholeMilliseconds} ms, " +
                "a pass for one new entry ${passTime.inWholeMilliseconds} ms.",
        )
        assertEquals(setOf(next.id), passed.headers.keys)
    }

    /** [entries] entries in one chain of one device, over [items] items in turn, each replacing its item's last. */
    private fun oneChain(
        items: Int,
        entries: Int,
    ): Built {
        val itemIds = List(items) { account.id() }
        val lastOf = mutableMapOf<Id, EntryHeader>()
        var last: EntryHeader? = null
        val headers = List(entries) { n ->
            val item = itemIds[n % items]
            account.entry(device, collection, item, prev = last, replaces = setOfNotNull(lastOf[item]))
                .also {
                    lastOf[item] = it
                    last = it
                }
        }
        val holdings = account.holdings(account.host, device, listOf(device, collection.create), headers)
        return Built(holdings, itemIds, lastOf, headers.last())
    }

    private inner class Built(
        val holdings: Holdings,
        val items: List<Id>,
        val lastOf: Map<Id, EntryHeader>,
        val last: EntryHeader,
    ) {
        /** The next entry of the chain, for [item]. */
        fun nextEntry(item: Id): EntryHeader =
            account.entry(device, collection, item, prev = last, replaces = setOf(lastOf.getValue(item)))
    }
}

private fun Holdings.withEntry(entry: EntryHeader): Holdings =
    copy(headers = headers + (entry.id to entry), payloads = payloads + entry.id)
