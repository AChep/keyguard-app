package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The store as the protocol module's `Questions`: on an account with entries written straight
 * through the writer and the store, each question gives what the same question gives over the
 * loaded holdings, and the holdings are what was written.
 */
class NativeAccountStoreQuestionsTest {
    @Test
    fun `each question gives what it gives over the loaded holdings`() {
        val account = newTestNativeAccount()
        val place = WritePlace.Collection(account.collection)
        val written = mutableListOf<EntryHeader>()

        // Several items.
        val items = List(3) { newItemId() }
        items.forEachIndexed { index, item ->
            val parts = listOf(value("/type", "\"Login\""), value("/name", "\"Item $index\""))
            written += account.write(place, item, time(index), parts)
        }
        // A chain of ten entries, on one item.
        val chained = items.first()
        repeat(10) { index ->
            written += account.write(place, chained, time(10 + index), listOf(value("/notes", "\"Note $index\"")))
        }
        // An entry that names two others: the last of /notes and the first of /name.
        val naming = account.write(
            place = place,
            item = chained,
            time = time(30),
            set = listOf(value("/name", "\"Renamed\""), value("/notes", "\"Both\"")),
        ).single()
        written += naming
        assertEquals(2, naming.change.replaces.size)
        // A private-part entry: the person's view of an item.
        val view = ItemIds(account.primitives).view(account.collection, items[1])
        written += account.write(WritePlace.PrivatePart, view, time(40), listOf(value("/favorite", "true")))
        // A header held without its payload.
        val bare = account.write(place, items[2], time(50), listOf(value("/notes", "\"Gone\"")), withPayload = false)
        written += bare

        account.database.transaction {
            val store = account.store()
            val holdings = store.holdings()
            // The holdings are what was written, from the bytes and the columns alone.
            assertEquals(written.associateBy { it.id }, holdings.headers)
            assertEquals(written.map { it.id }.toSet() - bare.single().id, holdings.payloads)
            assertEquals(StatementsHeld.of(holdings), store.statements())

            // The facts the passes left are those a rebuild gives.
            val facts = rebuild(holdings).headers
            assertEquals(facts, store.heldHeaders().associate { it.header.id to checkNotNull(it.facts) })

            assertQuestions(store, holdings, facts)
        }
    }

    @Test
    fun `rebuild reads bare headers once and repairs the item index in both directions`() {
        val driver = CountingDriver(openDriver())
        val account = newTestNativeAccount(driver = driver)
        val place = WritePlace.Collection(account.collection)
        val (known, unknown, incomplete) = List(3) { index ->
            val parts = listOf(value("/name", "\"Name\""))
            account.write(place, newItemId(), time(index), parts, withPayload = false).single()
        }
        fun change(
            header: EntryHeader,
            columns: String,
        ) {
            driver.execute(null, "UPDATE nativeEntry SET $columns WHERE entryId = ?", 1) {
                bindBytes(0, header.id.toByteArray())
            }
        }
        // The device statement places no item. A row without an opened what has no header.
        change(known, "collection = NULL, readable = NULL")
        change(unknown, "auth = dev")
        change(incomplete, "what = NULL, collection = dev, readable = NULL")

        driver.headers = 0
        val outcome = account.rebuild()
        assertEquals(3, driver.headers)
        val store = account.store()
        val holdings = store.holdings()
        assertEquals(setOf(known.id, unknown.id), holdings.headers.keys)
        assertEquals(rebuild(holdings).headers, outcome.headers)
        assertQuestions(store, holdings, outcome.headers)
        assertTrue(store.item(ItemKey(null, known.change.item)).isEmpty())
        assertTrue(store.item(ItemKey(account.collection, unknown.change.item)).isEmpty())
        val row = account.database.nativeEntryQueries
            .getByEntryId(account.accountId, incomplete.id.toByteArray()).executeAsOne()
        assertEquals(incomplete.device, Id.of(checkNotNull(row.collection)))
        assertNull(row.readable)
    }

    private fun assertQuestions(
        store: NativeAccountStore,
        holdings: Holdings,
        facts: Map<Id, HeaderFacts>,
    ) {
        val statements = StatementsHeld.of(holdings)
        val headers = holdings.headers.values
        fun held(list: Collection<EntryHeader>) = list.map { HeldHeader(it, facts[it.id]) }.toSet()

        headers.forEach { header ->
            assertEquals(HeldHeader(header, facts[header.id]), store.header(header.id))
            assertEquals(held(headers.filter { it.prev == header.id }), store.following(header.id).toSet())
            assertEquals(held(headers.filter { header.id in it.change.replaces }), store.naming(header.id).toSet())
            assertEquals(held(headers.filter { it.chain == header.chain }), store.chain(header.chain).toSet())
            val item = statements.itemOf(header)
            assertEquals(held(headers.filter { statements.itemOf(it) == item }), store.item(item).toSet())
            val payload = when (header.id) {
                in holdings.payloads -> PayloadState.Held
                in holdings.erased -> PayloadState.Erased
                else -> PayloadState.Absent
            }
            assertEquals(payload, store.payload(header.id))
        }
        // An id the device does not hold.
        val unknown = Id.of(ByteArray(32) { 7 })
        assertNull(store.header(unknown))
        assertTrue(store.following(unknown).isEmpty())
        assertTrue(store.naming(unknown).isEmpty())
        assertTrue(store.item(ItemKey(holdings.account.host, Id.of(ByteArray(16) { 7 }))).isEmpty())
        assertEquals(PayloadState.Absent, store.payload(unknown))
    }

    private fun time(index: Int): ULong = 1_794_960_000_000uL + index.toULong()
}
