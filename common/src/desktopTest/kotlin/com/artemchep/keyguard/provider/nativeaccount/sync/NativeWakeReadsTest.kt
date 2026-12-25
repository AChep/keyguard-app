package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.give.WaitsFor
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.text
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What an arrival reads of the inbox under the lock: one query for
 * each distinct thing that woke, whatever many headers of one chain came, counted in rows read.
 */
class NativeWakeReadsTest {
    private val driver = InboxCountingDriver(openDriver())
    private val a = firstDevice("A")
    private val b = pairDevice(a, "B", driver = driver)

    init {
        settle(listOf(a, b))
    }

    @Test
    fun `an empty inbox is checked once until the first put in the transaction`() {
        b.locked { database ->
            database.transaction {
                val inbox = NativeInboxStore(database, b.accountId)
                val kind = NativeInboxKind.Entry
                val id = a.device
                driver.queries.set(0)
                repeat(TAKEN) {
                    assertEquals(null, inbox.get(a.device, kind, id))
                    assertTrue(inbox.storedParts(kind, id).isEmpty())
                    inbox.remove(a.device, kind, id)
                }
                assertTrue(inbox.woken(listOf(NativeWake.Pass)).isEmpty())
                assertEquals(1L, driver.queries.get())
                val row = NativeWaiting(a.device, kind, id, byteArrayOf(1), null, null, emptyMap(), asked = false)
                inbox.put(row, setOf(WaitsFor.Statement), b.now)
                assertNotNull(inbox.get(a.device, kind, id))
                assertEquals(a.device, inbox.storedParts(kind, id).single().giver)
                assertEquals(id, inbox.woken(listOf(NativeWake.Statements)).single().id)
                inbox.remove(a.device, kind, id)
                assertEquals(null, inbox.get(a.device, kind, id))
            }
        }
    }

    @Test
    fun `a bundle of many headers of one chain reads each object that waits for the chain once`() {
        val item = noteRow("Item", notes = "Value 0")
        a.saved(NativeChange.NewItem(item))
        repeat(TAKEN + WAITING - 1) { index ->
            val value = NativePartChange.Set("/notes", text("Value ${index + 1}"))
            a.saved(NativeChange.Parts(item.cipherId, listOf(value)))
        }
        val rows = handOverByHand(a, b).bundles.flatMap { it.entries }
        assertEquals(TAKEN + WAITING, rows.size)
        // The last ones first: each waits for the one before it, and for the chain.
        takeByHand(b, a, Bundle(entries = rows.drop(TAKEN)))
        assertEquals(WAITING.toLong(), b.inboxCount())
        driver.rows.set(0)
        takeByHand(b, a, Bundle(entries = rows.take(TAKEN)))
        val read = driver.rows.get()
        assertEquals(0L, b.inboxCount())
        assertEquals("Value ${TAKEN + WAITING - 1}", assertNotNull(b.cipher(item.cipherId)).data_.notes)
        println("Rows of the inbox read with their bytes: $read")
        assertTrue(read <= 2L * WAITING, "Read $read rows of the inbox for $WAITING that waited.")
    }

    @Test
    fun `a long chain that waits is taken whole in one round along it`() {
        val rows = longChain(a)
        // Every link but the first: each waits for the one before it.
        takeByHand(b, a, Bundle(entries = rows.drop(1)))
        assertEquals(LONG - 1L, b.inboxCount())
        driver.rows.set(0)
        takeByHand(b, a, Bundle(entries = rows.take(1)))
        assertEquals(0L, b.inboxCount())
        assertEquals(LONG - 1L, driver.rows.get(), "Each object that waited is read once.")
    }

    @Test
    fun `a long chain that a cut-off covers is taken whole in two rounds, from its last entry back`() {
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val rows = longChain(c, through = a)
        a.hostRemove(RemovalTarget.DeviceCut(c.device))
        val statements = handOverByHand(a, b).bundles.flatMap { it.statements }
        takeByHand(b, a, Bundle(statements = statements))
        // The cut names some of the last links, none more than 32 before the last: without all of
        // those, each link waits for the one after it.
        takeByHand(b, a, Bundle(entries = rows.dropLast(CUT_TAIL)))
        assertEquals(LONG - CUT_TAIL.toLong(), b.inboxCount())
        driver.rows.set(0)
        takeByHand(b, a, Bundle(entries = rows.takeLast(CUT_TAIL)))
        assertEquals(0L, b.inboxCount())
        val read = driver.rows.get()
        assertTrue(read <= 2L * LONG, "Read $read rows of the inbox for $LONG that waited.")
    }

    @Test
    fun `an object that woke and waits for the same as before is not written again`() {
        val rows = longChain(a)
        // The first link and the second are missing: the rest waits on where only the first comes.
        takeByHand(b, a, Bundle(entries = rows.drop(2)))
        driver.writes.set(0)
        takeByHand(b, a, Bundle(entries = rows.take(1)))
        assertEquals(LONG - 2L, b.inboxCount())
        assertEquals(0L, driver.writes.get(), "Nothing that waits changed.")
        takeByHand(b, a, Bundle(entries = listOf(rows[1])))
        assertEquals(0L, b.inboxCount())
    }

    /** The [LONG] entries of one save of [writer], in the order of their chain, as [through] hands them to [b]. */
    private fun longChain(
        writer: SyncDevice,
        through: SyncDevice = writer,
    ): List<BundleEntry> {
        writer.saved(*Array(LONG) { NativeChange.NewItem(noteRow("Item $it")) })
        if (through != writer) settle(listOf(through, writer))
        val read = { entry: BundleEntry ->
            assertIs<Read.Ok<HeaderObject>>(Entries(b.primitives).read(entry.header.toByteArray())).value
        }
        val rows = handOverByHand(through, b).bundles.flatMap { it.entries }
        assertEquals(LONG, rows.size)
        val byPrev = rows.associateBy { read(it).fields.place.prev }
        val first = rows.map { read(it) }.let { all ->
            val ids = all.mapTo(HashSet()) { it.id }
            all.single { it.fields.place.prev !in ids }.fields.place.prev
        }
        return generateSequence(byPrev.getValue(first)) { byPrev[read(it).id] }.toList()
            .also { assertEquals(LONG, it.size, "The save wrote one chain.") }
    }

    @Test
    fun `shareable intake reads waiting statement bytes once with an offer and never without one`() {
        val host = firstDevice(type = AccountType.Shareable)
        val reads = InboxCountingDriver(openDriver())
        val peer = pairDevice(host, "Peer", driver = reads)
        settle(listOf(host, peer))
        val offered = peer.locked { database ->
            val bytes = checkNotNull(peer.store().statementBytes(host.device))
            val waiting = NativeWaiting(
                host.device,
                NativeInboxKind.Statement,
                host.device,
                bytes,
                null,
                null,
                emptyMap(),
                asked = false,
            )
            NativeInboxStore(database, peer.accountId).put(waiting, setOf(WaitsFor.Statement), peer.now)
            PublicBytes(bytes)
        }

        reads.rows.set(0)
        takeByHand(peer, host, Bundle())
        val withoutOffer = reads.rows.getAndSet(0)
        assertEquals(1L, peer.inboxCount())
        takeByHand(peer, host, Bundle(statements = listOf(offered)))
        assertEquals(0L, peer.inboxCount())
        assertEquals(0L to 1L, withoutOffer to reads.rows.get())
    }

    private companion object {
        /** The headers of the chain the bundle brings. */
        const val TAKEN = 20

        /** The headers of the chain that wait for them. */
        const val WAITING = 20

        /** The headers of a chain that one round reads in several batches. */
        const val LONG = 2 * NATIVE_WAKE_BATCH + 88

        /** More of the last headers of a chain than a cut-off's names reach back over. */
        const val CUT_TAIL = 40
    }
}

/**
 * TEST ONLY: a driver that counts the rows of `nativeInbox` read with their bytes, and what is
 * written into it and into its index of waits.
 */
internal class InboxCountingDriver(private val inner: SqlDriver) : SqlDriver by inner {
    val rows = AtomicLong()
    val queries = AtomicLong()
    val writes = AtomicLong()

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        if (WRITE in sql) writes.incrementAndGet()
        return inner.execute(identifier, sql, parameters, binders)
    }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        if ("FROM nativeInbox" in sql) queries.incrementAndGet()
        val counted = "nativeInbox.bytes" in sql
        if (!counted) return inner.executeQuery(identifier, sql, mapper, parameters, binders)
        val counting: (SqlCursor) -> QueryResult<R> = { cursor -> mapper(CountingCursor(cursor, rows)) }
        return inner.executeQuery(identifier, sql, counting, parameters, binders)
    }

    private class CountingCursor(
        private val inner: SqlCursor,
        private val rows: AtomicLong,
    ) : SqlCursor by inner {
        override fun next(): QueryResult<Boolean> = inner.next().also { if (it.value) rows.incrementAndGet() }
    }

    private companion object {
        val WRITE = Regex("(INSERT OR IGNORE INTO|UPDATE) nativeInbox")
    }
}
