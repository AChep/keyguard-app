package com.artemchep.keyguard.feature.nativeaccount.keep

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.item.HeldItem
import com.artemchep.keyguard.feature.nativeaccount.item.heldItems
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswering
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The rows of the erasure table, each on its own, as a rebuild lists them. */
class ErasingRowsTest {
    private val account = TestAccount()
    private val hostDevice = account.deviceAdd(account.host)
    private val collection = account.create()
    private val item = account.id()

    @Test
    fun `row 1 - a value replaced by one this device holds is due`() {
        val first = account.entry(hostDevice, collection, item)
        val second = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val holdings = hostHoldings(first, second)

        assertEquals(setOf(ErasingRow.Replaced), rowsOf(holdings, first))
        assertEquals(emptySet(), rowsOf(holdings, second))
        val withoutValue = holdings.copy(payloads = setOf(first.id))
        assertEquals(emptySet(), rowsOf(withoutValue, first), "the value that replaced it is not held")
    }

    @Test
    fun `each password history field keeps its setter without walking all older passwords`() {
        val headers = mutableListOf<EntryHeader>()
        var visits = 0
        repeat(64) { i ->
            val last = headers.lastOrNull()
            val entry = account.entry(
                hostDevice,
                collection.id,
                KeyRef.OfCollection(collection.key),
                item,
                prev = last,
                set = setOf("/login/password", "/passwordHistory/$i"),
                replaces = setOfNotNull(last),
            )
            val edges = entry.change.replaces
            val counted = object : AbstractSet<Id>() {
                override val size get() = edges.size

                override fun iterator(): Iterator<Id> {
                    visits += size
                    return edges.iterator()
                }
            }
            headers += entry.copy(change = entry.change.copy(replaces = counted))
        }
        val holdings = hostHoldings(*headers.toTypedArray())
        val answers = DeviceAnswers.of(holdings)
        val held = heldItems(holdings, answers.headers, answers.fields).values.single()
        val rules = ErasingRules(holdings, answers.state, answers.headers.cutOffs)
        visits = 0
        val rows = rules.rows(held)
        assertEquals(headers.size, rows.size)
        assertTrue(rows.values.all { it.isEmpty() })
        assertTrue(visits in 1..(headers.size * 3), "Visited $visits edges for ${headers.size} versions.")
    }

    @Test
    fun `a deletion replaces a field with just one held setter`() {
        val first = account.entry(hostDevice, collection, item)
        val next = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val deletion = next.copy(change = next.change.copy(set = emptySet(), deleted = first.change.set))
        val holdings = hostHoldings(first, deletion).copy(payloads = setOf(first.id))
        assertEquals(setOf(ErasingRow.Replaced), rowsOf(holdings, first))
    }

    @Test
    fun `row 2 - the payloads of an item a purge names are due`() {
        val first = account.entry(hostDevice, collection, item)
        val holdings = hostHoldings(first, also = listOf(account.purge(collection, item)))

        assertEquals(setOf(ErasingRow.Purged), rowsOf(holdings, first))
    }

    @Test
    fun `row 3 - a void entry of another person's device is due and the person's own stays`() {
        val guest = account.personAdd()
        val guestDevice = account.deviceAdd(guest.id)
        val edit = account.grant(collection, guest.id, GrantLevel.Edit)
        val view = account.grant(collection, guest.id, GrantLevel.View)
        val written = account.entry(guestDevice, collection, item, auth = edit.id)
        // The cut-off names nothing of the guest's chain: everything on it is void.
        val revoke = account.revoke(edit, cuts = emptyMap())
        val statements = listOf(hostDevice, collection.create, guest, guestDevice, edit, view, revoke)
        val onHost = account.holdings(account.host, hostDevice, statements, listOf(written))
        val onGuest = account.holdings(guest.id, guestDevice, statements, listOf(written))

        assertEquals(setOf(ErasingRow.VoidOfAnotherPerson), rowsOf(onHost, written))
        assertEquals(emptySet(), rowsOf(onGuest, written), "a person's own change that a cut-off left out stays")
    }

    @Test
    fun `row 4 - a deleted collection's payloads are due on the host's device and stay on a guest's`() {
        val guest = account.personAdd()
        val guestDevice = account.deviceAdd(guest.id)
        val view = account.grant(collection, guest.id, GrantLevel.View)
        val first = account.entry(hostDevice, collection, item)
        val second = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val delete = account.collectionDelete(collection)
        val statements = listOf(hostDevice, collection.create, guest, guestDevice, view, delete)
        val onHost = account.holdings(account.host, hostDevice, statements, listOf(first, second))
        val onGuest = account.holdings(guest.id, guestDevice, statements, listOf(first, second))

        assertEquals(setOf(ErasingRow.CollectionDeleted), rowsOf(onHost, first), "row 4 comes before row 1")
        assertEquals(setOf(ErasingRow.CollectionDeleted), rowsOf(onHost, second))
        assertEquals(emptySet(), rowsOf(onGuest, first), "a collection it no longer reads is a kept copy")
    }

    @Test
    fun `a device that has stopped erases nothing`() {
        val first = account.entry(hostDevice, collection, item)
        val second = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val stopped = hostHoldings(
            first,
            second,
            also = listOf(account.purge(collection, item), account.deviceRemove(hostDevice, lost = false)),
        )

        assertEquals(emptySet(), rowsOf(stopped, first))
        assertEquals(emptySet(), rowsOf(stopped, second))
    }

    @Test
    fun `what a device reported lost replaced stays in a collection`() {
        val lostDevice = account.deviceAdd(account.host)
        val first = account.entry(hostDevice, collection, item)
        val second = account.entry(lostDevice, collection, item, replaces = setOf(first))
        val lost = account.deviceRemove(lostDevice, lost = true)
        val holdings = hostHoldings(first, second, also = listOf(lostDevice, lost))

        assertEquals(emptySet(), rowsOf(holdings, first))
    }

    @Test
    fun `only direct replacements by a lost device stay and the item is scanned once`() {
        val lost = account.deviceAdd(account.host)
        val first = account.entry(hostDevice, collection, item)
        val second = account.entry(hostDevice, collection, item, prev = first, replaces = setOf(first))
        val third = account.entry(hostDevice, collection, item, prev = second, replaces = setOf(second))
        val fourth = account.entry(hostDevice, collection, item, prev = third, replaces = setOf(third))
        val late = account.entry(lost, collection, item, replaces = setOf(second))
        val removed = account.deviceRemove(lost, lost = true)
        val holdings = hostHoldings(first, second, third, fourth, late, also = listOf(lost, removed))
        val answers = DeviceAnswers.of(holdings)
        val held = heldItems(holdings, answers.headers, answers.fields).values.single()
        var scans = 0
        var lookups = 0
        val headers = object : Map<Id, EntryHeader> by held.headers {
            override val values: Collection<EntryHeader>
                get() {
                    scans++
                    return held.headers.values
                }

            override fun get(key: Id): EntryHeader? {
                lookups++
                return held.headers[key]
            }
        }
        val rules = ErasingRules(holdings, answers.state, answers.headers.cutOffs)
        val counted = HeldItem(held.key, headers, held.verdicts, held.fields, held.payloads)
        val rows = ItemAnswering(answers.state, rules).answer(counted).payloads
        assertEquals(setOf(ErasingRow.Replaced), rows.getValue(first.id))
        assertEquals(emptySet(), rows.getValue(second.id))
        assertEquals(setOf(ErasingRow.Replaced), rows.getValue(third.id))
        assertEquals(emptySet(), rows.getValue(fourth.id))
        assertEquals(1, scans)
        assertTrue(lookups <= 2 * headers.size + 1, "Read $lookups headers for ${headers.size} versions.")
    }

    @Test
    fun `a private part goes by row 1 as it stands`() {
        val lostDevice = account.deviceAdd(account.host)
        val part = KeyRef.OfPrivatePart(account.host)
        val first = account.entry(hostDevice, account.host, part, item)
        val second = account.entry(lostDevice, account.host, part, item, replaces = setOf(first))
        val lost = account.deviceRemove(lostDevice, lost = true)
        val holdings = hostHoldings(first, second, also = listOf(lostDevice, lost))

        assertEquals(setOf(ErasingRow.Replaced), rowsOf(holdings, first, collection = account.host))
    }

    @Test
    fun `in a private account the host's device erases by the same rows`() {
        val private = TestAccount(AccountType.Private)
        val device = private.deviceAdd(private.host)
        val own = private.create()
        val entry = private.entry(device, own, item)
        val statements = listOf(device, own.create, private.purge(own, item))
        val holdings = private.holdings(private.host, device, statements, listOf(entry))

        assertEquals(setOf(ErasingRow.Purged), rowsOf(holdings, entry, collection = own.id))
    }

    private fun hostHoldings(
        vararg headers: EntryHeader,
        also: List<Statement> = emptyList(),
    ): Holdings {
        val statements = listOf(hostDevice, collection.create) + also
        return account.holdings(account.host, hostDevice, statements, headers.toList())
    }

    private fun rowsOf(
        holdings: Holdings,
        entry: EntryHeader,
        collection: Id = this.collection.id,
    ): Set<ErasingRow> {
        val item = rebuild(holdings).items.getValue(ItemKey(collection, entry.change.item))
        return item.payloads.getValue(entry.id)
    }
}
