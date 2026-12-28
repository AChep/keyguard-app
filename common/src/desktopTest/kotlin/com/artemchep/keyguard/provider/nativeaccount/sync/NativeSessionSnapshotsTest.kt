package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeSnapshotCounts
import com.artemchep.keyguard.provider.nativeaccount.testSnapshots
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sessions share the vault's statement snapshot:
 * sessions at one state load the statements once, a restart starts cold, a removal drops the
 * account's entry, and a plan is current only where both its number and its statements are.
 */
class NativeSessionSnapshotsTest {
    @Test
    fun `two sessions at one state load the statements once`() {
        val a = firstDevice("A", driver = CountingDriver(openDriver()))
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        // Settled: a new process of A meets both peers at the state it holds.
        a.restart()
        // The fixture's own check of each arrival rebuilds with a store of its own: not the sessions' loads.
        a.checkArrivals = false
        val loads = (a.driver as CountingDriver).statementLoads
        val before = loads.get()
        runBlocking {
            val counter = AtomicLong()
            val links = listOf(link(a, b, counter), link(a, c, counter))
            awaitQuiet(counter, *links.toTypedArray())
            links.forEach { it.link.cut() }
            links.flatMap { it.jobs }.forEach { it.cancelAndJoin() }
        }
        val counts = a.snapshots.counts()
        assertEquals(1, counts.misses, "$counts")
        assertEquals(1, counts.published, "$counts")
        assertTrue(counts.hits >= 1, "$counts")
        // The verify switch loads once more for each hit, to compare.
        if (!a.snapshots.verify) assertEquals(1, loads.get() - before, "Loads of A with two sessions.")
    }

    @Test
    fun `a restart starts with no snapshot`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))

        fun meet() = runBlocking {
            val counter = AtomicLong()
            val running = link(a, b, counter)
            awaitQuiet(counter, running)
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        meet()
        val old = a.snapshots
        assertEquals(1, old.counts().held)
        // A lock and an unlock: the vault's scope closes, and a new one opens.
        a.restart()
        assertEquals(0, old.counts().held)
        assertEquals(1, old.counts().dropped)
        assertEquals(NativeSnapshotCounts(0, 0, 0, 0, 0, 0), a.snapshots.counts())
        meet()
        assertEquals(1, a.snapshots.counts().misses)
    }

    @Test
    fun `a removal drops the account's snapshot inside the deletion`() {
        val a = firstDevice("A")
        a.locked { database ->
            database.transaction {
                a.sessions.handing.viewAt(database, a.accountId, a.device, a.now, transaction = this)
            }
        }
        assertEquals(1, a.snapshots.counts().held)
        a.locked { database ->
            database.transaction {
                database.accountQueries.deleteByAccountId(a.accountId)
                a.sessions.accountRemoved(a.accountId)
                assertEquals(0, a.snapshots.counts().held)
            }
        }
        assertEquals(1, a.snapshots.counts().dropped)
    }

    @Test
    fun `a plan is current while nothing changes and not after a take an erase or a signature check`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        a.saved(NativeChange.NewItem(noteRow("Bank", notes = "pin"), checkNotNull(a.testAccount).collection.toString()))
        val handing = a.sessions.handing
        val ends = b.endsToward(a)

        fun plan() = a.locked { database ->
            database.transactionWithResult {
                val store = handing.storeOf(database, a.accountId, this)
                checkNotNull(handing.plan(database, a.accountId, b.device, ends, emptySet(), PeerHas(), store = store))
            }
        }

        fun current(plan: NativeHandOverPlan) = a.locked { database ->
            database.transactionWithResult { handing.isCurrent(database, a.accountId, plan, this) }
        }

        val first = plan()
        val hits = a.snapshots.counts().hits
        assertTrue(current(first))
        assertTrue(a.snapshots.counts().hits > hits, "The check took no snapshot.")

        checkNotNull(a.testAccount).createCollection()
        assertFalse(current(first), "A take.")

        val second = plan()
        val entry = a.rows("SELECT hex(entryId) FROM nativePayload WHERE accountId = ? AND state = 'held'", 1).first()
        a.locked { database -> database.transaction { a.store().erasePayload(Id.parseHex(entry), a.now) } }
        assertFalse(current(second), "An erase.")

        // A fixture's own edit, which raises nothing, before the plan: the check is recorded again after it.
        val edit = "UPDATE nativeStatement SET personSigned = NULL WHERE accountId = ? AND statementId = ?"
        a.driver.execute(null, edit, 2) {
            bindString(0, a.accountId)
            bindBytes(1, b.device.toByteArray())
        }
        // What was published of the rows before the edit is not of the rows now: the test drops it.
        a.snapshots.drop(a.accountId)
        val third = plan()
        a.locked { database -> database.transaction { assertTrue(a.store().checkUncheckedSignatures()) } }
        assertFalse(current(third), "A signature check recorded.")
    }

    @Test
    fun `a plan made in a transaction that rolled back is not current at the number used again`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val handing = a.sessions.handing
        val ends = b.endsToward(a)
        val me = checkNotNull(a.testAccount)
        val plan = a.locked { database ->
            database.transactionWithResult {
                me.createCollection()
                val store = handing.storeOf(database, a.accountId, this)
                rollback(handing.plan(database, a.accountId, b.device, ends, emptySet(), PeerHas(), store = store))
            }
        }
        me.createCollection()
        assertEquals(checkNotNull(plan).stateNumber, a.locked { a.store().stateNumber() })
        val current = a.locked { database ->
            database.transactionWithResult { handing.isCurrent(database, a.accountId, plan, this) }
        }
        assertFalse(current)
    }

    @Test
    fun `a plan of another account at the same number is not current`() {
        val one = newTestNativeAccount(name = "One")
        val two = newTestNativeAccount(name = "Two", driver = one.driver, schema = false)
        val snapshots = testSnapshots()
        val handing = NativeHanding(one.primitives, snapshots)
        val peer = Id.of(ByteArray(32) { 7 })
        val plan = one.database.transactionWithResult {
            val store = handing.storeOf(one.database, one.accountId, this)
            checkNotNull(handing.plan(one.database, one.accountId, peer, null, emptySet(), PeerHas(), store = store))
        }
        val current = two.database.transactionWithResult {
            assertEquals(plan.stateNumber, two.store().stateNumber())
            handing.isCurrent(two.database, two.accountId, plan, this)
        }
        assertFalse(current)
    }

    @Test
    fun `a slice after the entry was dropped is the slice before`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val ends = b.endsToward(a)
        checkNotNull(a.testAccount).createCollection()
        val handing = a.sessions.handing

        fun plan() = a.locked { database ->
            database.transactionWithResult {
                val store = handing.storeOf(database, a.accountId, this)
                checkNotNull(handing.plan(database, a.accountId, b.device, ends, emptySet(), PeerHas(), store = store))
            }
        }

        // A plan moves on as it is sliced: each slice is of a plan of its own, made alike.
        fun slice(plan: NativeHandOverPlan) = a.locked { database ->
            database.transactionWithResult {
                handing.slice(
                    database,
                    a.accountId,
                    plan,
                    Int.MAX_VALUE,
                    emptyList(),
                    PeerHas(),
                    headerLimit = Int.MAX_VALUE,
                    transaction = this,
                )
            }
        }
        val before = assertNotNull(slice(plan()))
        assertTrue(before.bundles.any { it.statements.isNotEmpty() })
        val plan = plan()
        val misses = a.snapshots.counts().misses
        a.snapshots.drop(a.accountId)
        val after = assertNotNull(slice(plan))
        assertEquals(misses + 1, a.snapshots.counts().misses)
        assertEquals(before.bundles, after.bundles)
    }
}
