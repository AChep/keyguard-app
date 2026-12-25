package com.artemchep.keyguard.feature.nativeaccount.chain

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** Cut-offs. */
class CutOffsTest {
    private val account = TestAccount()
    private val hostDevice = account.deviceAdd(account.host)
    private val collection = account.create()
    private val item = account.id()

    @Test
    fun `a named entry needs no walk and its ancestors still come in backwards`() {
        val writer = account.deviceAdd(account.host)
        val first = account.entry(writer, collection, item)
        val middle = account.entry(writer, collection, item, prev = first)
        val last = account.entry(writer, collection, item, prev = middle)
        val cut = account.deviceCut(writer, mapOf(last.chain to setOf(last.id)))
        val statements = listOf(hostDevice, writer, collection.create, cut)
        val held = account.holdings(account.host, hostDevice, statements, emptyList())
        val state = AccountState.of(held)
        val keys = KeyState.of(held, state)
        val cuts = CutOffs(held, state)
        val headers = mutableMapOf<Id, EntryHeader>()
        val reads = mutableListOf<Id>()
        val lookup = { id: Id ->
            reads += id
            headers[id]
        }

        assertEquals(EntryAnswer.Take, judgeEntry(last, held, state, keys, cuts, lookup) { false })
        assertEquals(emptyList(), reads)
        headers[last.id] = last
        assertEquals(EntryAnswer.Outside, judgeEntry(first, held, state, keys, cuts, lookup) { false })
        assertEquals(EntryAnswer.Take, judgeEntry(middle, held, state, keys, cuts, lookup) { false })
        headers[middle.id] = middle
        assertEquals(EntryAnswer.Take, judgeEntry(first, held, state, keys, cuts, lookup) { false })
    }

    @Test
    fun `only an admitted chain entry proves its predecessor and the normal checks still apply`() {
        val writer = account.deviceAdd(account.host)
        val chain = buildList<EntryHeader> {
            repeat(4_000) { add(account.entry(writer, collection, item, prev = lastOrNull())) }
        }
        val tip = chain.last()
        val cut = account.deviceCut(writer, mapOf(tip.chain to setOf(tip.id)))
        val statements = listOf(hostDevice, writer, collection.create, cut)
        val held = account.holdings(account.host, hostDevice, statements, emptyList())
        val state = AccountState.of(held)
        val keys = KeyState.of(held, state)
        val cuts = CutOffs(held, state)
        val accepted = mutableMapOf<Id, EntryHeader>()
        var reads = 0
        val intake = EntryIntake(held, state, keys, cuts, { id ->
            reads++
            accepted[id]
        }) { false }
        assertEquals(EntryAnswer.Take, intake.judge(tip))
        assertEquals(EntryAnswer.Outside, intake.judge(chain[chain.lastIndex - 1]))
        reads = 0
        for (header in chain.asReversed()) {
            assertEquals(EntryAnswer.Refuse, intake.judge(header.copy(signed = false)))
            assertEquals(EntryAnswer.Take, intake.judge(header))
            accepted[header.id] = header
            intake.took(header)
        }
        assertEquals(0, reads)
    }

    @Test
    fun `a batch agrees with fresh walks over gaps branches and multiple cuts`() {
        val writer = account.deviceAdd(account.host)
        val other = account.create()
        val first = account.entry(writer, collection, item)
        val middle = account.entry(writer, collection, item, prev = first)
        val left = account.entry(writer, collection, item, prev = middle)
        val right = account.entry(writer, collection, item, prev = first)
        val outside = account.entry(writer, collection, item, prev = right)
        val foreign = account.entry(writer, other, item)
        val broken = account.entry(writer, collection, item, prev = foreign)
        val a = account.deviceCut(writer, mapOf(first.chain to setOf(left.id, broken.id)))
        val b = account.deviceCut(writer, mapOf(first.chain to setOf(right.id)))
        val statements = listOf(hostDevice, writer, collection.create, other.create, a, b)
        val held = account.holdings(account.host, hostDevice, statements, emptyList())
        val state = AccountState.of(held)
        val keys = KeyState.of(held, state)
        val cuts = CutOffs(held, state)
        val offers = listOf(first, middle, left, right, outside, foreign, broken)
        val random = Random(81)
        repeat(50) {
            val headers = mutableMapOf<Id, EntryHeader>()
            val batch = EntryIntake(held, state, keys, cuts, headers::get) { false }
            for (header in offers.shuffled(random) + offers.asReversed()) {
                if (header.id in headers) continue
                val expected = judgeEntry(header, held, state, keys, cuts, headers::get) { false }
                assertEquals(expected, batch.judge(header))
                if (expected == EntryAnswer.Take) {
                    headers[header.id] = header
                    batch.took(header)
                }
            }
            assertEquals(setOf(first.id, middle.id, left.id, right.id, broken.id), headers.keys)
        }
    }

    @Test
    fun `two cut-offs for one chain in one statement both apply each on its own`() {
        val guest = account.personAdd()
        val guestDevice = account.deviceAdd(guest.id)
        val edit = account.grant(collection, guest.id, GrantLevel.Edit)
        val first = account.entry(guestDevice, collection, item, auth = edit.id)
        val second = account.entry(guestDevice, collection, item, prev = first, replaces = setOf(first), auth = edit.id)
        // One cut-off names the first entry, the other the second: the first leaves the
        // second out, so the second is void; both keep the first inside.
        val revoke = account.revokeWithCuts(edit, mapOf(first.chain to listOf(setOf(first.id), setOf(second.id))))
        val statements = listOf(hostDevice, collection.create, guest, guestDevice, edit, revoke)
        val holdings = account.holdings(account.host, hostDevice, statements, listOf(first, second))

        val verdicts = rebuild(holdings).headers.mapValues { it.value.verdict }
        assertEquals(EntryVerdict.Counts, verdicts[first.id])
        assertEquals(EntryVerdict.Void, verdicts[second.id])

        // As the cut-offs of two statements would.
        val joined = account.revokeWithCuts(edit, mapOf(first.chain to listOf(setOf(first.id, second.id))))
        val one = account.holdings(
            account.host,
            hostDevice,
            listOf(hostDevice, collection.create, guest, guestDevice, edit, joined),
            listOf(first, second),
        )
        assertEquals(EntryVerdict.Counts, rebuild(one).headers.getValue(second.id).verdict)
    }
}
