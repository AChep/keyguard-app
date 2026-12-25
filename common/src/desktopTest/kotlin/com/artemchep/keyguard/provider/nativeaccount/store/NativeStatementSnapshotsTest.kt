package com.artemchep.keyguard.provider.nativeaccount.store

import app.cash.sqldelight.TransactionCallbacks
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.NativeTestAccount
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.queryRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.cast
import com.artemchep.keyguard.provider.nativeaccount.share.grantOf
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.settleRecorded
import com.artemchep.keyguard.provider.nativeaccount.share.takeAsArrival
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.addDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeFactory
import com.artemchep.keyguard.provider.nativeaccount.testSnapshots
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.lang.ref.WeakReference
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * The statement snapshot shared per account and state number: what
 * is published and when, what a lookup finds, and the invariant it rests on, that every
 * committed change of a statement row raises the account's number after it.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each rule of publication and lookup, and each kind of write.
class NativeStatementSnapshotsTest {
    // ------------------------------------------------------------------------ publication

    @Test
    fun `a take rolled back publishes nothing and the number used again finds the rows of the next take`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        val number = me.store().stateNumber()
        // A host's signing refused after its take: the statement and the raise roll back.
        val refused = me.database.transactionWithResult {
            val id = me.createCollection()
            val read = me.sharedStore(snapshots, this).statements()
            assertTrue(id in read.statements)
            rollback(id)
        }
        assertEquals(number, me.store().stateNumber())
        assertEquals(counts(misses = 1), snapshots.counts())
        // The next statement takes the number the refused one had.
        val taken = me.createCollection()
        assertEquals(number + 1, me.store().stateNumber())
        val first = me.database.transactionWithResult { me.sharedStore(snapshots, this).statements() }
        val second = me.database.transactionWithResult { me.sharedStore(snapshots, this).statements() }
        assertEquals(counts(hits = 1, misses = 2, published = 1, held = 1), snapshots.counts())
        assertSame(first, second)
        assertTrue(taken in second.statements)
        assertTrue(refused !in second.statements)
    }

    @Test
    fun `a read inside an outer transaction that raised is published at the number it commits with`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        val taken = me.database.transactionWithResult {
            val id = me.createCollection()
            // The read is in a transaction of its own inside the outer: its hook goes to the outer.
            me.database.transaction { me.sharedStore(snapshots, this).statements() }
            id
        }
        assertEquals(counts(misses = 1, published = 1, held = 1), snapshots.counts())
        val read = me.database.transactionWithResult { me.sharedStore(snapshots, this).statements() }
        assertEquals(1, snapshots.counts().hits)
        assertTrue(taken in read.statements)
    }

    @Test
    fun `a read inside an outer transaction is not published where the outer rolls back`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        val number = me.store().stateNumber()
        val refused = runCatching {
            me.database.transaction {
                me.createCollection()
                me.database.transaction { me.sharedStore(snapshots, this).statements() }
                error("The outer fails after the read.")
            }
        }
        assertTrue(refused.isFailure)
        assertEquals(number, me.store().stateNumber())
        assertEquals(counts(misses = 1), snapshots.counts())
    }

    @Test
    fun `a read is not published where its transaction raises the number after it`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        me.database.transaction {
            me.createCollection()
            me.sharedStore(snapshots, this).statements()
            me.createCollection()
        }
        assertEquals(counts(misses = 1, declined = 1), snapshots.counts())
        // A store that read before its own write is declined too: what it loaded is not what commits.
        me.database.transaction {
            val store = me.sharedStore(snapshots, this)
            store.statements()
            me.createCollection(by = store)
        }
        assertEquals(counts(misses = 2, declined = 2), snapshots.counts())
    }

    @Test
    fun `a store that took the snapshot and writes registers nothing and declines nothing`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        assertEquals(counts(misses = 1, published = 1, held = 1), snapshots.counts())
        val taken = me.database.transactionWithResult {
            val store = me.sharedStore(snapshots, this)
            store.statements()
            me.createCollection(by = store)
        }
        // A hit registers no publication: its write declines none. Only a load registers one.
        assertEquals(counts(hits = 1, misses = 1, published = 1, held = 1), snapshots.counts())
        val read = me.database.transactionWithResult { me.sharedStore(snapshots, this).statements() }
        assertEquals(counts(hits = 1, misses = 2, published = 2, held = 1), snapshots.counts())
        assertTrue(taken in read.statements)
    }

    @Test
    fun `a publication replaces the entry of its account`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        val number = me.store().stateNumber()
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        me.createCollection()
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        assertEquals(counts(misses = 2, published = 2, held = 1), snapshots.counts())
        // The entry of the old number is gone with its publication replaced.
        assertNull(snapshots.take(me.store(), number))
        assertNotNull(snapshots.take(me.store(), number + 1))
    }

    @Test
    fun `a failed read after commit declines publication and leaves the result and later hooks alone`() {
        val driver = FailingStateReads(openDriver())
        val me = newTestNativeAccount(driver = driver)
        val snapshots = testSnapshots()
        var later = false
        val result = me.database.transactionWithResult {
            afterCommit { driver.failing = IllegalStateException("The read failed.") }
            me.sharedStore(snapshots, this).statements()
            afterCommit { later = true }
            "committed"
        }
        driver.failing = null
        assertEquals("committed", result)
        assertTrue(later, "A hook after the publication did not run.")
        assertEquals(counts(misses = 1, declined = 1), snapshots.counts())

        // An error, not an exception: neither reaches the caller nor skips a later hook.
        var laterAfterError = false
        val afterError = me.database.transactionWithResult {
            afterCommit { driver.failing = AssertionError("The read failed.") }
            me.sharedStore(snapshots, this).statements()
            afterCommit { laterAfterError = true }
            "committed"
        }
        driver.failing = null
        assertEquals("committed", afterError)
        assertTrue(laterAfterError, "A hook after the publication did not run.")
        assertEquals(counts(misses = 2, declined = 2), snapshots.counts())

        // The account removed after the read: there is no number to publish at.
        me.database.transaction {
            me.sharedStore(snapshots, this).statements()
            me.database.accountQueries.deleteByAccountId(me.accountId)
        }
        assertEquals(counts(misses = 3, declined = 3), snapshots.counts())
    }

    @Test
    fun `a publication that waits for an outer commit keeps no store`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        me.database.transaction {
            // A nested save's read: its hook goes to this outer transaction, and waits for it.
            val read = me.database.transactionWithResult { readAndLetGo(me, snapshots, this) }
            assertTrue(collected(read), "The hook keeps the store that read.")
        }
        assertEquals(counts(misses = 1, published = 1, held = 1), snapshots.counts())
    }

    @Test
    fun `verify mode fails a hit whose entry holds the same statements in another order`() {
        val me = newTestNativeAccount()
        repeat(MORE_KEYS) { me.createCollection() }
        val snapshots = NativeStatementSnapshots(verify = true)

        fun publish(reordered: Boolean) = me.database.transaction {
            val store = me.store()
            val loaded = store.statements()
            val statements = if (reordered) {
                loaded.statements.entries.reversed().associate { it.toPair() }
            } else {
                loaded.statements
            }
            assertEquals(loaded.statements, statements, "As maps they are the same.")
            val number = store.stateNumber()
            val entry = GiverState.of(loaded.copy(statements = statements), me.primitives)
            snapshots.publish(me.accountId, store.account, store.person, store.device, number, entry) { number }
        }
        publish(reordered = false)
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        publish(reordered = true)
        val failed = runCatching { me.database.transaction { me.sharedStore(snapshots, this).statements() } }
        assertTrue(failed.exceptionOrNull()?.message.orEmpty().contains("differs"), "$failed")
        assertEquals(2, snapshots.counts().hits)
    }

    @Test
    fun `a failed child rolls its parent back and the parent's read is not published`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        val number = me.store().stateNumber()
        me.database.transaction {
            runCatching {
                me.database.transaction {
                    me.createCollection()
                    error("The child fails.")
                }
            }
            // The store registers on this transaction: it opens no child that could succeed after.
            me.sharedStore(snapshots, this).statements()
        }
        assertEquals(number, me.store().stateNumber(), "The parent committed after its child failed.")
        assertEquals(counts(misses = 1), snapshots.counts())

        // Why: in SQLDelight 2.4.1 the last child decides. A child that succeeds after the one
        // that failed lets the parent commit, with the failed child's writes.
        me.database.transaction {
            runCatching {
                me.database.transaction {
                    me.createCollection()
                    error("The child fails.")
                }
            }
            me.database.transaction { }
        }
        assertEquals(number + 1, me.store().stateNumber())
    }

    // ------------------------------------------------------------------------ the holder

    @Test
    fun `a removed account made again with the same id and number takes nothing of its first life`() {
        val me = newTestNativeAccount()
        val dropped = testSnapshots()
        val kept = testSnapshots()
        val first = me.createCollection()
        me.database.transaction {
            me.sharedStore(dropped, this).statements()
            me.sharedStore(kept, this).statements()
        }
        val number = me.store().stateNumber()
        // Removed as the vault removes an account: the entry goes inside the deletion.
        me.database.transaction {
            me.database.accountQueries.deleteByAccountId(me.accountId)
            dropped.drop(me.accountId)
        }
        assertEquals(1, dropped.counts().dropped)
        // Made again with the same id, host, person and device, and taken to the same number.
        me.database.transaction { testNativeFactory().install(me.database, me.token, me.draft, TEST_NOW) }
        val second = me.createCollection()
        assertEquals(number, me.store().stateNumber())

        val read = me.database.transactionWithResult { me.sharedStore(dropped, this).statements() }
        assertEquals(0, dropped.counts().hits)
        assertTrue(second in read.statements && first !in read.statements)
        // The key does match: a holder that did not drop the entry hands the first life out.
        val stale = me.database.transactionWithResult {
            val store = me.sharedStore(kept, this)
            assertNotNull(kept.take(store, store.stateNumber()))
        }
        assertTrue(first in stale.statements.statements)
    }

    @Test
    fun `readers on many threads force one entry to what one thread works out`() {
        val cast = cast()
        val h1 = cast.h1
        val snapshots = testSnapshots()
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(ROUNDS) {
                val (number, stores) = h1.locked { h1.store().stateNumber() to List(threads) { h1.store() } }
                val expected = answersOf(GiverState.of(h1.locked { h1.store().statements() }, h1.primitives))
                // A new entry each round, of a load of its own: every lazy is forced first by the readers.
                val store = stores.first()
                val candidate = GiverState.of(h1.locked { h1.store().statements() }, h1.primitives)
                snapshots.publish(h1.accountId, store.account, store.person, store.device, number, candidate) { number }
                val start = CountDownLatch(1)
                val answers = stores.map { reader ->
                    pool.submit(
                        Callable {
                            start.await()
                            answersOf(checkNotNull(snapshots.take(reader, number)))
                        },
                    )
                }
                start.countDown()
                answers.forEach { assertEquals(expected, it.get()) }
            }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(ROUNDS.toLong() * threads, snapshots.counts().hits)
    }

    @Test
    fun `closing the holder while a hook waits declines its publication and finds nothing after`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        me.database.transaction {
            // The vault locks between the commit and the publication.
            afterCommit { snapshots.close() }
            me.sharedStore(snapshots, this).statements()
        }
        assertEquals(counts(misses = 1, declined = 1), snapshots.counts())
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        assertEquals(counts(misses = 2, declined = 2), snapshots.counts())
    }

    @Test
    fun `closing the holder drops every entry`() {
        val me = newTestNativeAccount()
        val snapshots = testSnapshots()
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        snapshots.close()
        assertEquals(counts(misses = 1, published = 1, dropped = 1), snapshots.counts())
        assertNull(me.database.transactionWithResult { snapshots.take(me.store(), me.store().stateNumber()) })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the vault's task drops an entry nobody took for 20 minutes with no session running`() = runTest {
        val time = TestTimeSource()
        val snapshots = testSnapshots(time)
        val me = newTestNativeAccount()
        val sweeping = snapshots.expireIn(backgroundScope, every = 1.minutes)
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        time += 19.minutes
        advanceTimeBy(1.minutes + 1.seconds)
        runCurrent()
        assertEquals(1, snapshots.counts().held)
        // A lookup is a use: the entry stays 20 minutes after it.
        me.database.transaction { me.sharedStore(snapshots, this).statements() }
        time += 19.minutes
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(1, snapshots.counts().held)
        time += 1.minutes
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(counts(hits = 1, misses = 1, published = 1, dropped = 1), snapshots.counts())
        sweeping.cancel()
    }

    // ------------------------------------------------------------------------ the invariant

    @Test
    fun `the oracle notes a statement write that no raise follows`() {
        val oracle = SnapshotOracleDriver(openDriver())
        val me = newTestNativeAccount(driver = oracle)
        assertEquals(emptyList(), oracle.unraised)
        assertTrue(oracle.seen("insert") > 0)
        val touch = "UPDATE nativeStatement SET receivedAt = receivedAt + 1 WHERE accountId = ?"
        // A write and then a raise: what the store does.
        me.database.transaction {
            oracle.execute(null, touch, 1) { bindString(0, me.accountId) }
            me.database.nativeAccountStateQueries.raiseStateNumber(me.accountId)
        }
        assertEquals(emptyList(), oracle.unraised)
        // A write with no raise.
        me.database.transaction { oracle.execute(null, touch, 1) { bindString(0, me.accountId) } }
        assertEquals(listOf("${me.accountId} update"), oracle.unraised.distinct())
        oracle.unraised.clear()
        // A write after the raise of the same transaction.
        me.database.transaction {
            me.database.nativeAccountStateQueries.raiseStateNumber(me.accountId)
            oracle.execute(null, touch, 1) { bindString(0, me.accountId) }
        }
        assertEquals(listOf("${me.accountId} update"), oracle.unraised.distinct())
        oracle.unraised.clear()
        // A test's own edit outside a transaction is forgotten when the next one begins.
        oracle.execute(null, touch, 1) { bindString(0, me.accountId) }
        me.database.transaction { }
        assertEquals(emptyList(), oracle.unraised)
    }

    @Test
    fun `the oracle notes the writes of every connection to the database`() {
        val file = createTempDirectory("native-snapshot-oracle").resolve("vault.db")
        val one = SnapshotOracleDriver(fileDriver(file.toString()))
        val me = newTestNativeAccount(driver = one)
        val two = SnapshotOracleDriver(fileDriver(file.toString()))
        val database = createUploadTestDatabase(two)
        database.transaction {
            two.execute(null, "UPDATE nativeStatement SET receivedAt = receivedAt + 1 WHERE accountId = ?", 1) {
                bindString(0, me.accountId)
            }
        }
        assertEquals(listOf("${me.accountId} update"), two.unraised.distinct())
        one.close()
        two.close()
    }

    @Test
    fun `the oracle keeps the evidence of a commit that another connection writes after before its check`() {
        val file = createTempDirectory("native-snapshot-oracle").resolve("vault.db")
        val one = SnapshotOracleDriver(fileDriver(file.toString()))
        val me = newTestNativeAccount(driver = one)
        val two = SnapshotOracleDriver(fileDriver(file.toString()))
        val other = createUploadTestDatabase(two)
        val touch = "UPDATE nativeStatement SET receivedAt = receivedAt + 1 WHERE accountId = ?"
        // Between this commit and its check, a transaction of another connection begins, raises
        // the same account's number and commits: it neither forgets the write nor takes it.
        one.beforeCheck = {
            one.beforeCheck = null
            other.transaction { other.nativeAccountStateQueries.raiseStateNumber(me.accountId) }
        }
        me.database.transaction { one.execute(null, touch, 1) { bindString(0, me.accountId) } }
        assertEquals(listOf("${me.accountId} update"), one.unraised.distinct())
        assertEquals(emptyList(), two.unraised)
        one.close()
        two.close()
    }

    @Test
    fun `a statement the host signs and takes raises the number after its writes`() {
        val oracle = SnapshotOracleDriver(openDriver())
        val host = firstDevice("Host", driver = oracle, type = AccountType.Shareable)
        val inserts = oracle.seen("insert")
        host.hostCreate("Family")
        assertTrue(oracle.seen("insert") > inserts)
        assertEquals(emptyList(), oracle.unraised)
    }

    @Test
    fun `statements an arrival takes raise the number after their writes`() {
        val host = firstDevice("Host", type = AccountType.Shareable)
        val oracle = SnapshotOracleDriver(openDriver())
        val guest = inviteGuest(host, "Guest", driver = oracle)
        host.hostCreate("Family")
        val inserts = oracle.seen("insert")
        handOver(host, guest)
        assertTrue(oracle.seen("insert") > inserts)
        assertEquals(emptyList(), oracle.unraised)
    }

    @Test
    fun `a void deviceAdd taken and kept beside a header raises the number after each write`() {
        val oracle = SnapshotOracleDriver(openDriver())
        val host = firstDevice("Host", driver = oracle, type = AccountType.Shareable)
        val guest = inviteGuest(host, "Guest")
        host.hostRemove(RemovalTarget.PersonRemove(guest.person))
        val added = addDevice(guest)
        val late = guest.locked { checkNotNull(guest.store().statementBytes(added)) }
        val read = assertNotNull(readStatement(host, late))
        val states = oracle.seen("state")
        host.locked { database ->
            database.transaction {
                assertEquals(StatementAnswer.Void, host.store().takeStatement(late, host.now))
            }
            database.transaction { host.store().keepBeside(read, host.now) }
        }
        assertTrue(oracle.seen("state") > states)
        assertEquals(emptyList(), oracle.unraised)
    }

    @Test
    fun `a signature check recorded raises the number after its writes`() {
        val oracle = SnapshotOracleDriver(openDriver())
        val host = firstDevice("Host", driver = oracle, type = AccountType.Shareable)
        val family = host.hostCreate("Family")
        // A fixture's own edit, outside a transaction: the check is to be recorded again.
        oracle.execute(
            null,
            "UPDATE nativeStatement SET personSigned = NULL WHERE accountId = ? AND statementId = ?",
            2,
        ) {
            bindString(0, host.accountId)
            bindBytes(1, family.toByteArray())
        }
        val signatures = oracle.seen("signatures")
        host.locked { database -> database.transaction { assertTrue(host.store().checkUncheckedSignatures()) } }
        assertTrue(oracle.seen("signatures") > signatures)
        assertEquals(emptyList(), oracle.unraised)
    }

    @Test
    fun `a removed account leaves no note of the rows its removal deleted`() {
        val oracle = SnapshotOracleDriver(openDriver())
        val me = newTestNativeAccount(driver = oracle)
        me.database.transaction { me.database.accountQueries.deleteByAccountId(me.accountId) }
        assertTrue(oracle.seen("delete") > 0)
        assertEquals(emptyList(), oracle.unraised)
    }

    // ------------------------------------------------------------------------ what a hit reads (M3)

    @Test
    fun `an addressed grant taken on a snapshot reads only the statement that declares its key`() {
        val host = firstDevice("Host", type = AccountType.Shareable)
        val reads = StatementReadsDriver(openDriver())
        val guest = inviteGuest(host, "Guest", driver = reads)
        val family = host.hostCreate("Family")
        repeat(HISTORY) { host.hostCreate("Other $it") }
        val hit = takeGrant(host, guest, reads, family, "Addressed grant")
        assertTrue(hit.pointReads <= POINT_READS_OF_ONE_TAKE, "Point reads on a hit: $hit")
    }

    @Test
    fun `a grant of a collection of many keys taken on a snapshot reads their declarations at once`() {
        val host = firstDevice("Host", type = AccountType.Shareable)
        val reads = StatementReadsDriver(openDriver())
        val guest = inviteGuest(host, "Guest", driver = reads)
        val family = host.hostCreate("Family")
        // Each revoke declares a new key of the collection, and a later grant of it boxes each.
        repeat(MORE_KEYS) {
            val other = inviteGuest(host, "Other $it")
            host.hostRemove(RemovalTarget.Revoke(host.hostGrant(family, other.person, GrantLevel.View)))
        }
        val hit = takeGrant(host, guest, reads, family, "Grant of many keys")
        assertEquals(1, hit.bulkReads, "Bulk reads on a hit: $hit")
        assertTrue(hit.pointReads <= POINT_READS_OF_ONE_TAKE, "Point reads on a hit: $hit")
    }

    /**
     * [host]'s grant of [family] to [guest], taken as an arrival is, once with a store of its own
     * and once with one that took a snapshot, each rolled back: the keys both stored must be the
     * same. What the take on the snapshot read.
     */
    private fun takeGrant(
        host: SyncDevice,
        guest: SyncDevice,
        reads: StatementReadsDriver,
        family: Id,
        label: String,
    ): StatementReads {
        handOver(host, guest)
        val grant = host.hostGrant(family, guest.person, GrantLevel.Edit)
        val bytes = host.locked { checkNotNull(host.store().statementBytes(grant)) }
        val snapshots = testSnapshots()
        guest.locked { database -> database.transaction { guest.sharedStore(snapshots, this).statements() } }

        fun take(shared: Boolean) = guest.locked { database ->
            database.transactionWithResult {
                val before = reads.counts()
                val store = if (shared) guest.sharedStore(snapshots, this) else guest.store()
                // As an arrival takes it: the keys of its box are stored ([NativeAccountStore.recordTaken]).
                assertEquals(listOf(grant), guest.takeAsArrival(store, listOf(bytes), guest.now).taken.map { it.id })
                val used = reads.counts() - before
                rollback(used to store.storedKeys())
            }
        }
        val (miss, missKeys) = take(shared = false)
        val (hit, hitKeys) = take(shared = true)
        println("$label, miss: $miss")
        println("$label, hit: $hit")
        assertEquals(missKeys, hitKeys)
        assertTrue(missKeys.any { it.collection == family })
        assertEquals(1, miss.loads)
        // The verify switch loads once more to compare.
        assertEquals(if (snapshots.verify) 1 else 0, hit.loads)
        if (!snapshots.verify) assertTrue(hit.decoded < miss.decoded, "Bytes on a hit: $hit, on a miss: $miss")
        return hit
    }

    @Test
    fun `a loss on a snapshot reads the bytes of its kept copy at once`() {
        val cast = cast(firstDevice("H1", type = AccountType.Shareable))
        listOf("Bank", "Mail").forEach {
            cast.h1.saved(NativeChange.NewItem(noteRow(it, notes = "pin"), cast.family.toString()))
        }
        repeat(HISTORY) { cast.h1.hostCreate("Other $it") }
        settleRecorded(cast.devices)
        val revoke = cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        val bytes = cast.h1.locked { checkNotNull(cast.h1.store().statementBytes(revoke)) }
        val reads = StatementReadsDriver(cast.a1.driver)
        val ann = cast.a1.reopened(reads)
        val snapshots = testSnapshots()
        ann.locked { database -> database.transaction { ann.sharedStore(snapshots, this, database).statements() } }

        fun take(shared: Boolean) = ann.locked { database ->
            database.transactionWithResult {
                val before = reads.counts()
                val store = if (shared) {
                    ann.sharedStore(snapshots, this, database)
                } else {
                    NativeAccountStore(database, ann.token, ann.primitives)
                }
                assertEquals(listOf(revoke), ann.takeAsArrival(store, listOf(bytes), ann.now).taken.map { it.id })
                val used = reads.counts() - before
                val copies = NativeKeptCopies(database, NativeAccountStore(database, ann.token, ann.primitives))
                    .copiesOf(cast.family)
                rollback(used to (copies to copiedBytesOf(ann)))
            }
        }
        val (miss, missCopies) = take(shared = false)
        val (hit, hitCopies) = take(shared = true)
        println("Loss, miss: $miss")
        println("Loss, hit: $hit")
        assertEquals(1, missCopies.first.size)
        // By value, each statement and its bytes as saved: not only as many of each.
        assertEquals(missCopies, hitCopies)
        assertTrue(missCopies.second.size >= missCopies.first.single().statements.size)
        assertEquals(if (snapshots.verify) 1 else 0, hit.loads)
        assertEquals(1, hit.bulkReads, "Bulk reads on a hit: $hit")
        if (!snapshots.verify) assertTrue(hit.decoded < miss.decoded, "Bytes on a hit: $hit, on a miss: $miss")
        assertTrue(hit.pointReads <= POINT_READS_OF_ONE_TAKE, "Point reads on a hit: $hit")
    }

    @Test
    fun `the names of many persons on a snapshot take one read of their statements`() {
        val cast = cast(firstDevice("H1", type = AccountType.Shareable))
        repeat(MORE_PERSONS) { inviteGuest(cast.h1, "Guest $it") }
        val reads = StatementReadsDriver(cast.h1.driver)
        val host = cast.h1.reopened(reads)
        val snapshots = testSnapshots()
        host.locked { database -> database.transaction { host.sharedStore(snapshots, this, database).statements() } }

        fun names(shared: Boolean) = host.locked { database ->
            database.transactionWithResult {
                val before = reads.counts()
                val store = if (shared) {
                    host.sharedStore(snapshots, this, database)
                } else {
                    NativeAccountStore(database, host.token, host.primitives)
                }
                val names = store.giverState().state.people.keys.associateWith { store.personName(it) }
                val records = store.recordStatements().map { it.id }
                Triple(reads.counts() - before, names, records)
            }
        }
        val (miss, missNames, missRecords) = names(shared = false)
        val (hit, hitNames, hitRecords) = names(shared = true)
        println("Names, miss: $miss")
        println("Names, hit: $hit")
        assertTrue(missNames.size > FEW_POINT_READS + 1, "Persons: ${missNames.size}")
        assertEquals(missNames, hitNames)
        assertEquals(missRecords, hitRecords)
        assertEquals(if (snapshots.verify) 1 else 0, hit.loads)
        assertEquals(1, hit.bulkReads, "Bulk reads on a hit: $hit")
        assertTrue(hit.pointReads <= FEW_POINT_READS, "Point reads on a hit: $hit")
        if (!snapshots.verify) assertTrue(hit.decoded < miss.decoded, "Bytes on a hit: $hit, on a miss: $miss")
    }

    @Test
    fun `statements a removal drops on a snapshot are read at once before they lose their bytes`() {
        val few = dropped(adds = 1)
        val many = dropped(adds = MANY)
        println("Dropped, 1 add of Ben's: $few")
        println("Dropped, $MANY adds of Ben's: $many")
        // A hit reads beyond a miss the statements it lacks objects of: not one more for each dropped.
        assertTrue(many.extra <= few.extra, "Point reads beyond a miss grow with the statements dropped: $few, $many")
        assertTrue(many.extra <= POINT_READS_OF_ONE_TAKE, "Point reads beyond a miss: $many")
    }

    /**
     * Ann holds [adds] `deviceAdd` statements of Ben's that the host does not. One arrival revokes
     * Ann's last grant of Family, then removes Ben, which makes them void: the loss holds them.
     * Taken once by a store of its own and once on a snapshot, each rolled back: the copies and
     * their saved bytes must be the same. What each read.
     */
    private fun dropped(adds: Int): Dropped {
        val cast = cast(firstDevice("H1", type = AccountType.Shareable))
        listOf("Bank", "Mail").forEach {
            cast.h1.saved(NativeChange.NewItem(noteRow(it, notes = "pin"), cast.family.toString()))
        }
        settleRecorded(cast.devices)
        val added = List(adds) { addDevice(cast.b1) }
        handOver(cast.b1, cast.a1)
        cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.ann)))
        cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.ben))
        val bytes = handOverByHand(cast.h1, cast.a1).bundles
            .flatMap { bundle -> bundle.statements.map { it.toByteArray() } }
        val reads = StatementReadsDriver(cast.a1.driver)
        val ann = cast.a1.reopened(reads)
        val snapshots = testSnapshots()
        ann.locked { database -> database.transaction { ann.sharedStore(snapshots, this, database).statements() } }

        fun take(shared: Boolean) = ann.locked { database ->
            database.transactionWithResult {
                val before = reads.counts()
                val store = if (shared) {
                    ann.sharedStore(snapshots, this, database)
                } else {
                    NativeAccountStore(database, ann.token, ann.primitives)
                }
                ann.takeAsArrival(store, bytes, ann.now)
                val used = reads.counts() - before
                val copies = NativeKeptCopies(database, NativeAccountStore(database, ann.token, ann.primitives))
                    .copiesOf(cast.family)
                rollback(used to (copies to copiedBytesOf(ann)))
            }
        }
        val (miss, missCopies) = take(shared = false)
        val (hit, hitCopies) = take(shared = true)
        assertEquals(missCopies, hitCopies)
        val copy = missCopies.first.single()
        assertTrue(copy.statements.keys.containsAll(added), "The loss holds every deviceAdd dropped.")
        val saved = missCopies.second
        added.forEach { id ->
            assertTrue(saved.any { it.startsWith("${id.toString().uppercase()}|") }, "No bytes of $id.")
        }
        assertEquals(if (snapshots.verify) 1 else 0, hit.loads)
        return Dropped(miss, hit)
    }

    private class Dropped(
        val miss: StatementReads,
        val hit: StatementReads,
    ) {
        /** The point reads a hit made beyond a miss: of the objects a load would have decoded. */
        val extra: Long get() = hit.pointReads - miss.pointReads

        override fun toString(): String = "miss $miss, hit $hit, extra $extra"
    }

    @Test
    fun `grants of many collections taken on a snapshot read their declarations at once in either order`() {
        listOf(true, false).forEach { createsFirst ->
            val (miss, hit) = manyBoxes(createsFirst)
            val extra = hit.pointReads - miss.pointReads
            val order = if (createsFirst) "creates, then grants" else "grants, then creates"
            println("$MANY boxes, $order, miss: $miss")
            println("$MANY boxes, $order, hit: $hit, extra $extra")
            assertTrue(extra <= POINT_READS_OF_ONE_TAKE, "Point reads beyond a miss, $order: $extra")
        }
    }

    /**
     * [MANY] collections the host makes, and a grant of each to a guest, each box naming the key
     * of a `create` of its own: the guest holds one kind, then takes the other in one arrival,
     * once by a store of its own and once on a snapshot, each rolled back. The keys both store
     * must be the same, one for each collection. What each read.
     */
    private fun manyBoxes(createsFirst: Boolean): Pair<StatementReads, StatementReads> {
        val host = firstDevice("Host", type = AccountType.Shareable)
        val reads = StatementReadsDriver(openDriver())
        val guest = inviteGuest(host, "Guest", driver = reads)
        handOver(host, guest)
        val creates = List(MANY) { host.hostCreate("Many $it") }
        val grants = creates.map { host.hostGrant(it, guest.person, GrantLevel.View) }
        val bytesOf = { ids: List<Id> -> host.locked { ids.map { checkNotNull(host.store().statementBytes(it)) } } }
        val (first, then) = if (createsFirst) creates to grants else grants to creates
        guest.locked { database ->
            database.transaction {
                assertEquals(first, guest.takeAsArrival(guest.store(), bytesOf(first), guest.now).taken.map { it.id })
            }
        }
        val offered = bytesOf(then)
        val snapshots = testSnapshots()
        guest.locked { database -> database.transaction { guest.sharedStore(snapshots, this).statements() } }

        fun take(shared: Boolean) = guest.locked { database ->
            database.transactionWithResult {
                val before = reads.counts()
                val store = if (shared) guest.sharedStore(snapshots, this) else guest.store()
                assertEquals(then, guest.takeAsArrival(store, offered, guest.now).taken.map { it.id })
                val used = reads.counts() - before
                rollback(used to store.storedKeys())
            }
        }
        val (miss, missKeys) = take(shared = false)
        val (hit, hitKeys) = take(shared = true)
        assertEquals(missKeys, hitKeys)
        assertTrue(missKeys.map { it.collection }.containsAll(creates), "A key of each collection: $missKeys")
        assertEquals(if (snapshots.verify) 1 else 0, hit.loads)
        if (!snapshots.verify) assertTrue(hit.decoded < miss.decoded, "Bytes on a hit: $hit, on a miss: $miss")
        return miss to hit
    }

    private companion object {
        const val ROUNDS = 100

        /** Statements dropped, or boxes taken, at once: more than a store reads one by one. */
        const val MANY = 8

        /** The guests invited beyond the cast's three: more persons than a store reads one by one. */
        const val MORE_PERSONS = 3

        /** The statements a store reads one by one before it reads the rest at once (the store's own). */
        const val FEW_POINT_READS = 4

        /** The keys a collection gets beyond its first: more declarations than a store reads one by one. */
        const val MORE_KEYS = 5

        /** Statements beyond the few a share makes, so that a hit that reads them all shows. */
        const val HISTORY = 12

        /** The statements one take reads by id at most: the signer's maker, and the declaration of a key. */
        const val POINT_READS_OF_ONE_TAKE = 4
    }
}

private fun counts(
    hits: Long = 0,
    misses: Long = 0,
    published: Long = 0,
    declined: Long = 0,
    dropped: Long = 0,
    held: Int = 0,
) = NativeSnapshotCounts(hits, misses, published, declined, dropped, held)

/**
 * The answers a giver's state gives, every lazy of it forced: compared by value, as `AccountState`
 * has no `equals` of its own.
 */
private fun answersOf(giver: GiverState): List<Any?> {
    val state = giver.state
    return listOf(
        giver.statements,
        giver.statementRows,
        state.counting,
        state.people,
        state.devices,
        state.access,
        state.created,
        state.deleted,
        state.collections,
        state.revoked,
        state.purged,
        state.minimumVersion,
        state.belowMinimum,
        giver.keys.held,
        giver.namedNotHeld,
        giver.activeByPerson,
        giver.notActive,
        giver.notActiveByPerson,
    )
}

private fun readStatement(
    device: SyncDevice,
    bytes: ByteArray,
) = (
    com.artemchep.keyguard.feature.nativeaccount.codec.Statements(device.primitives).read(bytes)
        as? com.artemchep.keyguard.feature.nativeaccount.codec.Read.Ok
    )?.value

/** A database file of its own connection, which enforces foreign keys. */
private fun fileDriver(path: String) = JdbcSqliteDriver(
    url = "jdbc:sqlite:$path",
    properties = Properties().apply { setProperty("foreign_keys", "true") },
)

/** [inner], whose reads of an account's state throw [failing] while it is set. */
private class FailingStateReads(private val inner: SqlDriver) : SqlDriver by inner {
    @Volatile
    var failing: Throwable? = null

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        failing?.takeIf { "FROM nativeAccountState" in sql }?.let { throw it }
        return inner.executeQuery(identifier, sql, mapper, parameters, binders)
    }
}

/** A store of [me] in [transaction] that read its statements, let go: only a weak reference to it is kept. */
private fun readAndLetGo(
    me: NativeTestAccount,
    snapshots: NativeStatementSnapshots,
    transaction: TransactionCallbacks,
): WeakReference<NativeAccountStore> {
    val store = me.sharedStore(snapshots, transaction)
    store.statements()
    return WeakReference(store)
}

/** `true` once [reference] is cleared, after full collections. */
@Suppress("ExplicitGarbageCollectionCall") // Whether anything keeps the store is seen after a collection.
private fun collected(reference: WeakReference<*>): Boolean {
    repeat(GC_TRIES) {
        if (reference.get() == null) return true
        System.gc()
        Thread.sleep(GC_PAUSE_MILLIS)
    }
    return reference.get() == null
}

private const val GC_TRIES = 20
private const val GC_PAUSE_MILLIS = 50L

/** Each statement the kept copies of [device] hold, with its bytes as saved: "ID|BYTES", by id. */
private fun copiedBytesOf(device: SyncDevice): List<String> = queryRows(
    device.driver,
    device.accountId,
    "SELECT hex(statementId), hex(bytes) FROM nativeCopyBytes WHERE accountId = ? ORDER BY 1",
    2,
)
