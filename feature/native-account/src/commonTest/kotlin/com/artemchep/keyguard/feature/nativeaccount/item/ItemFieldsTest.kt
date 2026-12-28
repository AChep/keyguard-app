package com.artemchep.keyguard.feature.nativeaccount.item

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.chain.CutOffs
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRow
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRules
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class ItemFieldsTest {
    private val account = TestAccount()
    private val writer = account.deviceAdd(account.host)
    private val collection = account.create()
    private val item = account.id()
    private val paths = listOf(FieldPath("/notes"), FieldPath("/name"), FieldPath("/login"))
    private val foreign = account.id()
    private val missing = account.id()

    @Test
    fun `field paths include sets then deletions once even when either side is empty`() {
        val original = account.entry(writer, collection, item).change
        val written = paths.take(2).toSet()
        val removed = paths.drop(1).toSet()
        assertEquals(emptySet(), original.copy(set = emptySet(), deleted = emptySet()).fields)
        assertEquals(written, original.copy(set = written, deleted = emptySet()).fields)
        assertEquals(removed, original.copy(set = emptySet(), deleted = removed).fields)
        assertEquals(paths, original.copy(set = written, deleted = removed).fields.toList())
    }

    @Test
    fun `one long history resolves without retaining the ancestry of every entry`() {
        val entries = buildList<EntryHeader> {
            repeat(10_000) {
                val last = lastOrNull()
                add(account.entry(writer, collection, item, prev = last, replaces = setOfNotNull(last)))
            }
        }
        val fields = ItemFields.of(entries, { EntryVerdict.Counts }, { false }, false)
        assertEquals(entries.last().id, fields.fields.values.single().winner)
        assertEquals(entries.size - 1, fields.seenBy(entries.last().id).size)
    }

    @Test
    fun `shared traversals agree with independent walks for conflicts missing entries and cycles`() {
        val random = Random(391)
        repeat(200) { index ->
            val entries = List(16) { account.entry(writer, collection, item) }
            val headers = entries.mapIndexed { i, header ->
                val pool = (if (index % 2 == 0) entries.take(i) else entries).map { it.id } + missing + foreign
                val changes = paths.shuffled(random).take(random.nextInt(1, paths.size + 1))
                val set = changes.filter { random.nextBoolean() }.toSet()
                header.copy(
                    change = header.change.copy(
                        set = set,
                        deleted = changes.toSet() - set,
                        replaces = List(random.nextInt(4)) { pool.random(random) }.toSet(),
                        time = random.nextInt(4).toULong(),
                    ),
                )
            }.shuffled(random)
            val verdicts = headers.associate { it.id to EntryVerdict.entries.random(random) }
            val payloads = headers.filter { it.change.set.isNotEmpty() && random.nextBoolean() }.map { it.id }.toSet()
            checkHistory(headers, verdicts, payloads)
        }
    }

    @Test
    fun `shared candidates still distinguish pending entries and a deletion without a payload`() {
        val original = account.entry(writer, collection, item)
        val old = original.copy(change = original.change.copy(set = paths.toSet()))
        val edit = account.entry(writer, collection, item, prev = old, replaces = setOf(old))
        val mixed = edit.copy(change = edit.change.copy(set = setOf(paths.last()), deleted = paths.take(2).toSet()))
        val pending = account.entry(writer, collection, item, prev = mixed, replaces = setOf(mixed))
        val waiting = pending.copy(change = pending.change.copy(set = setOf(paths.first())))
        val verdicts = mapOf(
            old.id to EntryVerdict.Counts,
            mixed.id to EntryVerdict.Counts,
            waiting.id to EntryVerdict.CannotTell,
        )
        val headers = listOf(old, mixed, waiting)
        checkHistory(headers, verdicts, setOf(old.id))
        checkHistory(headers, verdicts, setOf(old.id, mixed.id))
    }

    private fun checkHistory(
        headers: List<EntryHeader>,
        verdicts: Map<Id, EntryVerdict>,
        payloads: Set<Id>,
    ) {
        val byId = headers.associateBy { it.id }
        val fields = ItemFields.of(headers, verdicts::get, { it == foreign }, false)
        val seen = headers.associate { it.id to ancestors(it, byId) }
        for (header in headers) assertEquals(seen[header.id], fields.seenBy(header.id))
        val lacking = headers.flatMap { it.change.replaces }.filter { it == missing }.toSet()
        assertEquals(lacking, fields.lacking)

        fun unseen(candidates: List<Id>) = candidates.filter { id ->
            candidates.none { other -> other != id && id in seen.getValue(other) }
        }.toSet()
        for (path in paths) {
            val candidates = headers.filter { path in it.change.fields && verdicts[it.id] != EntryVerdict.Void }
            if (candidates.any { verdicts[it.id] == EntryVerdict.PendingCut }) {
                assertEquals(Field.Pending, fields.fields[path])
                continue
            }
            val counts = candidates.map { it.id }.filter { verdicts[it] == EntryVerdict.Counts }
            val rest = unseen(counts)
            val winner = rest.maxWithOrNull(compareBy<Id>({ byId.getValue(it).change.time }, { it }))
            val expected = if (candidates.isEmpty()) {
                null
            } else {
                Field(
                    winner,
                    rest - setOfNotNull(winner),
                    rest + unseen(candidates.map { it.id }),
                )
            }
            assertEquals(expected, fields.fields[path])
        }
        val holdings = account.holdings(account.host, writer, listOf(writer, collection.create), headers)
        val state = AccountState.of(holdings)
        val rules = ErasingRules(holdings, state, CutOffs(holdings, state))
        val rows = rules.rows(HeldItem(ItemKey(collection.id, item), byId, verdicts, fields, payloads))
        for (id in payloads) {
            val replaced = replaced(id, headers, verdicts, payloads, seen)
            val safeToErase = replaced && EntryVerdict.PendingCut !in verdicts.values
            assertEquals(safeToErase, ErasingRow.Replaced in rows.getValue(id))
        }
    }

    private fun replaced(
        id: Id,
        headers: List<EntryHeader>,
        verdicts: Map<Id, EntryVerdict>,
        payloads: Set<Id>,
        seen: Map<Id, Set<Id>>,
    ): Boolean = headers.first { it.id == id }.change.set.all { path ->
        headers.any { other ->
            other.id != id && verdicts[other.id] == EntryVerdict.Counts && id in seen.getValue(other.id) &&
                (path in other.change.deleted || (other.id in payloads && path in other.change.set))
        }
    }

    private fun ancestors(
        entry: EntryHeader,
        byId: Map<Id, EntryHeader>,
    ): Set<Id> {
        val seen = mutableSetOf<Id>()
        fun visit(id: Id) {
            if (id != foreign && seen.add(id)) byId[id]?.change?.replaces?.forEach(::visit)
        }
        entry.change.replaces.forEach(::visit)
        return seen
    }
}
