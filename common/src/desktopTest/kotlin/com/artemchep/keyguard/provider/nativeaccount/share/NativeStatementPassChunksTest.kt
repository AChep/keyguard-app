package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.nativeSnapshot
import com.artemchep.keyguard.provider.nativeaccount.newItemId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStatementChange
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStatementPass
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.provider.nativeaccount.value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A statement's pass writes the rows of its items a chunk at a time, with what it reads of the
 * account read once for each chunk: the rows, their revisions, the asks and the timers come out
 * as a pass of one item at a time (chunks of one) writes them, for a `purge`, a `deviceCut`
 * and a `revoke` after which the device keeps its access. Each refreshes more items than a
 * chunk holds, and some of them have an item of the same id in a lower collection. Of three
 * items of one id, the highest's is the row once purges took the two lower ones', one by one.
 */
class NativeStatementPassChunksTest {
    @Test
    fun purgeWritesTheRowsOfAPassOfOneItemAtATime() {
        val account = Account()
        account.readerWrites(handTo = listOf(account.host, account.second))
        // A row of an id in two collections is the lower one's: those go in a purge of that one.
        val answer = account.host.purge(account.family.map(account.host::read))
        val statements = (answer as NativeHostAnswer.Signed).statements
        assertEquals(2, statements.size, "One purge for each collection.")
        account.second.assertChunksWriteWhatOneAtATimeWrites(account.host, statements, ITEMS)
    }

    @Test
    fun deviceCutWritesTheRowsOfAPassOfOneItemAtATime() {
        val account = Account()
        // The host's device never sees these: the cut leaves them out, the second device has them.
        account.readerWrites(handTo = listOf(account.second))
        val cut = account.host.hostRemove(RemovalTarget.DeviceCut(account.reader.device))
        account.second.assertChunksWriteWhatOneAtATimeWrites(account.host, listOf(cut), ITEMS)
    }

    @Test
    fun revokeThatKeepsAccessWritesTheRowsOfAPassOfOneItemAtATime() {
        val account = Account()
        account.readerWrites(handTo = listOf(account.host, account.second))
        val revoke = account.host.hostRemove(RemovalTarget.Revoke(account.grant))
        account.second.assertChunksWriteWhatOneAtATimeWrites(account.host, listOf(revoke), ITEMS)
    }

    @Test
    fun purgesOfTheTwoLowerOfThreeItemsOfOneIdShowTheHighest() = assertPurgesShowTheHighest(besides = 0)

    @Test
    fun purgesOfTheTwoLowerOfThreeItemsOfOneIdAmongOthersShowTheHighest() = assertPurgesShowTheHighest(besides = 3)

    /**
     * Three collections the second device reads each have a login of one id: the lowest's is the
     * row. The host purges the lowest's alone, then the middle one's alone, with [besides] more
     * items of the middle one, so that a chunk of the default size reads the placements ahead.
     * The lowest's purged item still places the id, and the highest's is then the row, written
     * at a new revision, through a pass of one item at a time and through one in chunks.
     */
    private fun assertPurgesShowTheHighest(besides: Int) {
        val host = shareableHost()
        val (lower, middle, higher) = List(COLLECTIONS) { host.hostCreate("Collection $it") }.sorted()
        val second = pairDevice(host, "Second")
        handOver(host, second)
        val account = checkNotNull(host.testAccount)
        var time = host.now.toEpochMilliseconds().toULong()
        val login = listOf(value("/type", text("Login")), value("/name", text("Same id")))
        val item = newItemId()
        listOf(lower, middle, higher).forEach { account.write(WritePlace.Collection(it), item, time++, login) }
        val others = List(besides) { newItemId() }
        others.forEach { account.write(WritePlace.Collection(middle), it, time++, login) }
        host.locked { NativeAccountRows(it, host.store(), host.primitives).rebuild(host.now) }
        handOver(host, second)
        val cipherId = ItemIds.text(item)
        assertEquals(setOf(lower.toString()), second.cipher(cipherId)?.data_?.collectionIds)

        account.purge(listOf(item), of = lower)
        handOver(host, second)
        assertEquals(setOf(middle.toString()), second.cipher(cipherId)?.data_?.collectionIds)

        val purge = account.purge(listOf(item) + others, of = middle)
        val statements = listOf(purge.statement.id)
        val revision = second.rows("SELECT revision FROM nativeAccountState WHERE accountId = ?", 1).single()
        val read = {
            val row = second.cipher(cipherId)
            Triple(row?.data_?.collectionIds, row?.dataRevCounter, second.snapshot())
        }
        val one = second.pass(statements, listOf(purge.bytes), chunk = 1, read)
        val chunked = second.pass(statements, listOf(purge.bytes), chunk = null, read)
        for ((name, shown) in listOf("one at a time" to one, "chunked" to chunked)) {
            assertEquals(setOf(higher.toString()), shown.first, "$name: the highest's item is not the row.")
            val written = checkNotNull(shown.second)
            assertTrue(written > revision.toLong(), "$name: the row kept revision $written, not after $revision.")
        }
        assertEquals(one.third, chunked.third)
    }

    /**
     * A shareable account: the host's device, the host's second device, and a reader who may
     * edit Family; and two more collections, one lower than Family by id and one higher, which
     * get items of the same ids as some of Family's.
     */
    private class Account {
        val host = shareableHost()

        /** Three collections by id: Family is the middle one. */
        private val made = List(COLLECTIONS) { host.hostCreate("Collection $it") }.sorted()
        val lowerId = made[0]
        val familyId = made[1]
        val higherId = made[2]
        val second = pairDevice(host, "Second")
        val reader = inviteGuest(host, "Reader")
        val grant = host.hostGrant(familyId, reader.person, GrantLevel.Edit)

        /** The rows of the reader's items in Family. */
        val family = mutableListOf<String>()

        init {
            handOver(host, reader)
            handOver(host, second)
        }

        /**
         * The reader writes [ITEMS] items to Family, hands them to each of [handTo], and the
         * host's device writes a login of the same id as [SAME_ID] of them to the lower and to
         * the higher collection, which it hands to the second device.
         */
        fun readerWrites(handTo: List<SyncDevice>) {
            repeat(ITEMS / BATCH) { batch ->
                val rows = List(BATCH) { noteRow("Item ${batch * BATCH + it}", notes = "Text") }
                reader.saved(*rows.map { NativeChange.NewItem(it, familyId.toString()) }.toTypedArray())
                family += rows.map { it.cipherId }
            }
            handTo.forEach { handOver(reader, it) }
            val account = checkNotNull(host.testAccount)
            var time = host.now.toEpochMilliseconds().toULong()
            // A login shows a row: the lower collection's is then the row of its id.
            val sameId = listOf(value("/type", text("Login")), value("/name", text("Same id")))
            for (collection in listOf(lowerId, higherId)) {
                family.take(SAME_ID).forEach { cipherId ->
                    val item = checkNotNull(ItemIds.item(cipherId))
                    account.write(WritePlace.Collection(collection), item, time++, sameId)
                }
            }
            host.locked { NativeAccountRows(it, host.store(), host.primitives).rebuild(host.now) }
            handOver(host, second)
        }
    }

    /**
     * Takes [statements] of [signer] in a transaction, then runs the pass in chunks of one and
     * in chunks of the default size, each from the same state: both write the same rows, at the
     * same revisions, the same asks and timers. The pass refreshed at least [refreshed] items.
     */
    private fun SyncDevice.assertChunksWriteWhatOneAtATimeWrites(
        signer: SyncDevice,
        statements: List<Id>,
        refreshed: Int,
    ) {
        val bytes = statements.map { checkNotNull(signer.store().statementBytes(it)) }
        val before = snapshot()
        val one = pass(statements, bytes, chunk = 1) { snapshot() }
        val chunked = pass(statements, bytes, chunk = null) { snapshot() }
        assertEquals(before, snapshot(), "The passes were not rolled back.")
        assertTrue(refreshed > NativeStatementPass.CHUNK, "The scenario does not fill a chunk.")
        assertEquals(one.keys, chunked.keys)
        for ((table, rows) in one) assertEquals(rows, chunked[table], table)
        val was = before.getValue("revisions").toSet()
        val now = one.getValue("revisions").toSet()
        val changed = ((was - now) + (now - was)).mapTo(mutableSetOf()) { it.substringBeforeLast('|') }
        assertTrue(changed.size >= refreshed, "Only ${changed.size} rows were written or taken away, not $refreshed.")
    }

    /** Takes [statements] and runs the pass in a transaction, which is rolled back: what [read] reads before that. */
    private fun <T> SyncDevice.pass(
        statements: List<Id>,
        bytes: List<ByteArray>,
        chunk: Int?,
        read: () -> T,
    ): T = locked { database ->
        database.transactionWithResult {
            val store = store()
            bytes.forEach { assertEquals(StatementAnswer.Take, store.takeStatement(it, now)) }
            statements.forEach(store::storeKeysOf)
            val rows = NativeAccountRows(database, store, primitives)
            val pass = if (chunk == null) {
                NativeStatementPass(database, store, rows, now, ensureActive = {})
            } else {
                NativeStatementPass(database, store, rows, now, ensureActive = {}, chunk = chunk)
            }
            assertTrue(pass.apply(NativeStatementChange(statements)), "The pass declined; a rebuild would run.")
            rollback(read())
        }
    }

    /** The rows with their revisions, the asks, and the rest [nativeSnapshot] compares. */
    private fun SyncDevice.snapshot() = nativeSnapshot(driver, accountId) + mapOf(
        "revisions" to rows(
            "SELECT 'cipher', cipherId, dataRevCounter FROM cipher WHERE accountId = ?1 UNION ALL " +
                "SELECT 'collection', collectionId, revision FROM collection WHERE accountId = ?1 UNION ALL " +
                "SELECT 'folder', folderId, revision FROM folder WHERE accountId = ?1 ORDER BY 1, 2",
            3,
        ),
        "counter" to rows("SELECT revision, stateNumber FROM nativeAccountState WHERE accountId = ?", 2),
        "asks" to rows(
            "SELECT hex(collection), hex(item), kind, hex(entryId) FROM nativeAsk " +
                "WHERE accountId = ? ORDER BY 1, 2, 3, 4",
            4,
        ),
    )

    private companion object {
        const val ITEMS = 300
        const val BATCH = 20
        const val SAME_ID = 40
        const val COLLECTIONS = 3
    }
}
