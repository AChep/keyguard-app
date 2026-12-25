package com.artemchep.keyguard.provider.nativeaccount.link

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueAdded
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueItem
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxKind
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_LEAVE_ROWS
import com.artemchep.keyguard.provider.nativeaccount.sync.NATIVE_RETRY_AFTER_FLOOR_MS
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.activeDevices
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.leaveBackOff
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.slotOf
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.tinyMail
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The giving side of the mailbox: what is still to be left, when an item is left and for whom,
 * how a removal stops a leave, what goes when, and how a device learns what another lacks.
 * Devices are made offline by stopping their links; nothing waits a fixed time.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each way a leave goes, and what they share.
class NativeMailboxLeaveTest {
    /** A short grace, so that a leave follows a save at once. */
    private val quick = FAST_LINK_TIMINGS.copy(leaveGraceMs = 200L)

    @Test
    fun `an item is left for a device that is not online, and it takes it`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("Left for B", notes = "Its payload")
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            va.hold()
            eventually { va.link() != null }
            a.saved(NativeChange.NewItem(item))
            eventually { mail.slot(a, b).isNotEmpty() && a.outbox(b).isEmpty() }
            assertTrue(mail.opened(a, b).any { bundle -> bundle.entries.any { it.payload != null } })
        }
        // A is not online: B's link brings what A left.
        LinkedVault(b, mail.relay, timings = quick).use { vb ->
            assertTrue(vb.links.exchange(b.accountId))
            assertEquals("Left for B", b.nameOf(item.cipherId))
            assertEquals("Its payload", b.notesOf(item.cipherId))
            assertTrue(mail.slot(a, b).isEmpty())
        }
        assertTrue(a.outbox(b).isEmpty())
    }

    @Test
    fun `with a session open nothing is left, and the rows go once the session gave them`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            LinkedVault(b, mail.relay, timings = quick).use { vb ->
                va.hold()
                vb.hold()
                eventually { a.sessions.isOpen(a.accountId, b.device) && b.sessions.isOpen(b.accountId, a.device) }
                val item = noteRow("By the session")
                a.saved(NativeChange.NewItem(item))
                eventually { b.nameOf(item.cipherId) == "By the session" }
                eventually { a.outbox(b).isEmpty() }
                // Nothing of it went in an item: at most ends, left before the session opened.
                assertTrue(mail.opened(a, b).all { it.entries.isEmpty() && it.statements.isEmpty() })
            }
        }
    }

    @Test
    fun `an entry of a third device reaches one that is not online through the device it came to`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val beforeC = a.outbox(c)
        val beforeB = a.outbox(b)
        // C hands A its entry, and goes offline.
        val item = noteRow("Of C")
        c.saved(NativeChange.NewItem(item))
        handOverByHand(c, a).bundles.forEach { takeByHand(a, c, it) }
        assertEquals("Of C", a.nameOf(item.cipherId))
        // No row is written for the device a thing came from.
        assertEquals(beforeC, a.outbox(c))
        assertTrue(a.outbox(b).size > beforeB.size)
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            va.hold()
            eventually { mail.slot(a, b).isNotEmpty() && a.outbox(b).isEmpty() }
        }
        LinkedVault(b, mail.relay, timings = quick).use { vb ->
            vb.links.exchange(b.accountId)
            assertEquals("Of C", b.nameOf(item.cipherId))
        }
    }

    @Test
    fun `of more than two devices of a person, rows are written for the two met last`() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val d = pairDevice(a, "D")
        settle(listOf(a, b, c, d))
        a.locked { database ->
            val peers = NativePeers(database, a.accountId)
            peers.recordMet(b.device, TEST_NOW + 3.days)
            peers.recordMet(c.device, TEST_NOW + 2.days)
            peers.recordMet(d.device, TEST_NOW + 1.days)
        }
        val before = listOf(b, c, d).associateWith { a.outbox(it.device) }
        a.saved(NativeChange.NewItem(noteRow("Two of three")))
        assertTrue(a.outbox(b.device).size > before.getValue(b).size)
        assertTrue(a.outbox(c.device).size > before.getValue(c).size)
        assertEquals(before.getValue(d), a.outbox(d.device))
    }

    /**
     * A removal is appended without deleting unread items from the device's slot.
     */
    @Test
    fun `a removal of a device that is not online is left in its slot, beside the earlier items`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            va.hold()
            eventually { va.link() != null }
            a.saved(NativeChange.NewItem(noteRow("Before the removal")))
            eventually { mail.opened(a, b).any { it.entries.isNotEmpty() } && a.outbox(b).isEmpty() }
            val earlier = mail.slot(a, b).map { it.entry }.toSet()
            val requests = mail.mailbox.queueRequests.size
            val held = a.heldStatements()
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
            val removal = (a.heldStatements() - held).single()
            // A keeps no room with anyone now.
            eventually { va.link()?.peers?.isEmpty() == true }
            eventually { mail.slot(a, b).size > earlier.size }
            assertTrue(mail.slot(a, b).map { it.entry }.containsAll(earlier))
            val letter = mail.opened(a, b).last()
            assertTrue(letter.entries.isEmpty())
            assertTrue(removal in letter.statementIds(a))
            // The letter went beside the earlier items: nothing was deleted.
            val since = mail.mailbox.queueRequests.drop(requests)
            assertTrue(since.none { it == "DELETE" || it == "DELETE_MANY" }, since.toString())
        }
        LinkedVault(b, mail.relay, timings = quick).use { vb ->
            vb.links.exchange(b.accountId)
            // B took its removal and has stopped.
            assertFalse(b.locked { b.device in activeDevices(b.store()) })
        }
    }

    @Test
    fun `vault deletion notification leaves a mailbox write alone`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val writing = CompletableDeferred<kotlinx.coroutines.Job>()
        val gate = CompletableDeferred<Unit>()
        val slot = slotOf(a, b)
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot && writing.complete(currentCoroutineContext().job)) gate.await()
            null
        }
        a.saved(NativeChange.NewItem(noteRow("Held")))
        LinkedVault(a, mail.relay, timings = quick, queues = KeyguardRelayQueues { queue }).use { vault ->
            vault.hold()
            val job = writing.await()
            try {
                val connector = vault.connectorOf()
                // Exercise only the notification inside the transaction. The link stays open.
                val cancelled = a.locked { a.sessions.accountRemoved(a.accountId) }
                assertTrue(cancelled.isEmpty())
                // The write stays blocked: what the notification set off is over first.
                if (connector.isClosed) {
                    // A closed connector ends its hold once its WebSockets are done.
                    eventually { vault.link()?.relay?.value == null }
                } else {
                    // The rooms stopped, and nothing waits for what they queued.
                    eventually { vault.link()?.peers?.isEmpty() == true }
                    withTimeout(10.seconds) { connector.awaitDrained() }
                }
                assertTrue(job.isActive, "The notification cancelled a mailbox write.")
                assertNotNull(vault.link()?.relay?.value, "The notification ended the mailbox hold.")
            } finally {
                gate.complete(Unit)
            }
            eventually { mail.opened(a, b).any { it.entries.isNotEmpty() } }
        }
    }

    @Test
    fun `a removal taken while an add toward the device waits where it takes a cancellation`() =
        removalWhileAdding(cancellable = true)

    @Test
    fun `a removal taken while an add toward the device waits where it takes no cancellation`() =
        removalWhileAdding(cancellable = false)

    /**
     * While an add to B is pending, A removes B. The removal must wait for the add to finish or
     * acknowledge cancellation. A completed add stays in the slot. Only the removal may follow it.
     */
    private fun removalWhileAdding(cancellable: Boolean) = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val events = Collections.synchronizedList(mutableListOf<String>())
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holding = AtomicBoolean(true)
        val slot = slotOf(a, b)
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot && holding.getAndSet(false)) {
                started.complete(Unit)
                try {
                    if (cancellable) gate.await() else withContext(NonCancellable) { gate.await() }
                    events += "add ended"
                } catch (e: CancellationException) {
                    events += "add cancelled"
                    throw e
                }
            }
            null
        }
        // Saved first: the first add toward B carries the entry.
        a.saved(NativeChange.NewItem(noteRow("Held")))
        LinkedVault(a, mail.relay, timings = quick, queues = KeyguardRelayQueues { queue }).use { va ->
            va.hold()
            started.await()
            val stateNumber = a.stateNumber()
            val held = a.heldStatements()
            val removal = async {
                assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
                events += "removal returned"
            }
            if (cancellable) {
                removal.await()
                assertEquals(listOf("add cancelled", "removal returned"), events.toList())
            } else {
                // The removal is taken, and its operation waits for the add.
                eventually { a.stateNumber() > stateNumber }
                assertTrue(removal.isActive)
                assertEquals(emptyList(), events.toList())
                gate.complete(Unit)
                removal.await()
                assertEquals(listOf("add ended", "removal returned"), events.toList())
            }
            val statement = (a.heldStatements() - held).single()
            eventually {
                val bundles = mail.opened(a, b)
                bundles.any { statement in it.statementIds(a) } && a.outbox(b).isEmpty()
            }
            val bundles = mail.opened(a, b)
            assertTrue(bundles.filter { statement in it.statementIds(a) }.all { it.entries.isEmpty() })
            assertEquals(if (cancellable) 0 else 1, bundles.count { it.entries.isNotEmpty() })
        }
    }

    @Test
    fun `what was made from a state that moved on is dropped, and made again from the new one`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("Purged meanwhile")
        val held = a.heldStatements()
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            val once = AtomicBoolean(true)
            va.links.leave.beforeCheck = { _, _ ->
                if (once.getAndSet(false)) assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(item.cipherId))))
            }
            // Saved first: the first leave is of the entry.
            a.saved(NativeChange.NewItem(item))
            va.hold()
            eventually { va.links.leave.dropped.value == 1 }
            val purge = (a.heldStatements() - held).single()
            eventually { a.outbox(b).isEmpty() && mail.slot(a, b).isNotEmpty() }
            // Only what was made again went: with the statement taken meanwhile, and the entry.
            val bundles = mail.opened(a, b)
            assertTrue(bundles.any { purge in it.statementIds(a) })
            assertTrue(bundles.any { it.entries.isNotEmpty() })
            assertEquals(bundles.size, va.links.leave.left.value)
        }
    }

    @Test
    fun `an item the relay lost is left again once the device shows its ends`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("Lost once")
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            va.hold()
            a.saved(NativeChange.NewItem(item))
            eventually { mail.slot(a, b).isNotEmpty() && a.outbox(b).isEmpty() }
        }
        // The relay loses it.
        val slot = slotOf(a, b)
        mail.slot(a, b).forEach { runBlocking { mail.mailbox.delete(RelayQueueRef(mail.ticket, slot), it.entry) } }
        // B fetches nothing, and tells A its ends.
        LinkedVault(b, mail.relay, timings = quick).use { vb ->
            vb.hold()
            eventually { vb.link()?.rounds?.value?.let { it >= 1 } == true }
            eventually { mail.slot(b, a).isNotEmpty() }
            assertEquals(null, b.nameOf(item.cipherId))
        }
        // A takes B's ends, and leaves what B lacks again.
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            va.hold()
            eventually { mail.opened(a, b).any { it.entries.isNotEmpty() } && a.outbox(b).isEmpty() }
        }
        LinkedVault(b, mail.relay, timings = quick).use { vb ->
            vb.links.exchange(b.accountId)
            assertEquals("Lost once", b.nameOf(item.cipherId))
        }
    }

    @Test
    fun `a full slot, a full relay and an error keep the rows, and the back-off holds`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val slot = slotOf(a, b)
        val attempts = Collections.synchronizedList(mutableListOf<TimeSource.Monotonic.ValueTimeMark>())
        val queue = AddsQueue(mail.mailbox) { ref, index ->
            if (ref.slot != slot) return@AddsQueue null
            attempts += TimeSource.Monotonic.markNow()
            when (index) {
                // The relay asks for longer than the back-off: the back-off is sooner.
                0 -> RelayQueueResult.SlotFull(retryAfterSeconds = 60L)

                1 -> RelayQueueResult.RetryLater(RelayMailboxError.STORAGE_FULL, retryAfterSeconds = null)

                2 -> error("The connection broke.")

                else -> null
            }
        }
        val timings = quick.copy(leaveRetryMs = 300L, leaveRetryMaxMs = 1_000L)
        val item = noteRow("After three tries")
        // Saved first: the first add toward B carries the entry.
        a.saved(NativeChange.NewItem(item))
        LinkedVault(a, mail.relay, timings = timings, queues = KeyguardRelayQueues { queue }).use { va ->
            va.hold()
            eventually { attempts.size >= 1 }
            assertTrue(a.outbox(b).isNotEmpty())
            eventually { mail.slot(a, b).isNotEmpty() && a.outbox(b).isEmpty() }
            assertEquals(4, attempts.size)
            // 300 ms, then doubled, then the most there is.
            val gaps = attempts.zipWithNext { first, next -> (next - first).inWholeMilliseconds }
            listOf(300L, 600L, 1_000L).zip(gaps).forEach { (wait, gap) -> assertTrue(gap >= wait, gaps.toString()) }
        }
        LinkedVault(b, mail.relay, timings = quick).use { vb ->
            vb.links.exchange(b.accountId)
            assertEquals("After three tries", b.nameOf(item.cipherId))
        }
    }

    @Test
    fun `an entry too large for an item is not left, its row goes, and a session hands it`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // Its payload is padded to 229,376 bytes: with its seal, more than an item holds.
        val item = noteRow("Large", notes = "x".repeat(210_000))
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            va.hold()
            eventually { va.link() != null }
            a.saved(NativeChange.NewItem(item))
            eventually { a.outbox(b).isEmpty() }
            // At most ends went: the entry goes by session.
            assertTrue(mail.opened(a, b).all { it.entries.isEmpty() })
        }
        settle(listOf(a, b))
        assertEquals("Large", b.nameOf(item.cipherId))
    }

    @Test
    fun `a relay without queue slots is left nothing, and the rows still age`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        assertEquals(0, a.outboxCount())
        val old = TEST_NOW - 31.days
        // Fewer rows than the cap: only their age takes the old ones.
        a.locked { database ->
            database.transaction {
                val outbox = NativeOutbox(database, a.accountId)
                repeat(10) { outbox.add(b.device, NativeOutboxKind.ENTRY, randomId(), old.toEpochMilliseconds()) }
                repeat(20) { index ->
                    outbox.add(b.device, NativeOutboxKind.ENTRY, randomId(), TEST_NOW.toEpochMilliseconds() + index)
                }
            }
        }
        assertEquals(30, a.outboxCount())
        LinkedVault(a, relay, timings = quick).use { va ->
            va.hold()
            eventually { a.outboxCount() == 20 }
            val oldest = a.rows("SELECT min(addedAt) FROM nativeOutbox WHERE accountId = ?", 1).single()
            assertEquals(TEST_NOW.toEpochMilliseconds(), oldest.toLong())
            a.saved(NativeChange.NewItem(noteRow("Never left")))
            assertEquals(0, va.links.leave.left.value)
        }
    }

    @Test
    fun `the rows of one receiver are cut to a limit, the oldest first`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // None is old: only the cap takes them.
        a.locked { database ->
            database.transaction {
                val outbox = NativeOutbox(database, a.accountId)
                repeat(4_100) { index ->
                    outbox.add(b.device, NativeOutboxKind.ENTRY, randomId(), TEST_NOW.toEpochMilliseconds() + index)
                }
            }
        }
        assertEquals(4_100, a.outboxCount())
        LinkedVault(a, relay, timings = quick).use { va ->
            va.hold()
            eventually { a.outboxCount() == 4_096 }
            val oldest = a.rows("SELECT min(addedAt) FROM nativeOutbox WHERE accountId = ?", 1).single()
            assertEquals(TEST_NOW.toEpochMilliseconds() + 4, oldest.toLong())
        }
    }

    @Test
    fun `the entries of one save are left in the order of their chain`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.saved(*Array(40) { NativeChange.NewItem(noteRow("Item $it")) })
        val prevs = a.rows("SELECT hex(entryId), hex(prev) FROM nativeEntry WHERE accountId = ?", 2)
            .associate { row -> row.split("|").let { it[0].lowercase() to it[1].lowercase() } }
        val left = a.locked { NativeOutbox(it, a.accountId).rows(b.device, limit = 30).entries.map(Id::toString) }
        assertEquals(30, left.size)
        // Each after the one it follows: the first item left holds entries B can take.
        assertEquals(left.dropLast(1), left.drop(1).map(prevs::getValue))
        assertTrue(prevs.getValue(left.first()) !in a.outbox(b.device).map { it.substringAfter("|").lowercase() })
    }

    @Test
    fun `a save writes a row for each receiver of each entry, and reads no chain`() {
        val driver = CountingDriver(openDriver())
        val a = firstDevice("A", driver = driver)
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        // The statements that read a chain.
        driver.recording = true
        a.locked { database ->
            database.transaction {
                val store = a.store()
                store.chains().forEach { chain ->
                    store.chain(chain)
                    store.countingEnds(chain)
                    store.links(chain)
                }
            }
        }
        driver.recording = false
        val chainReads = driver.runs.filter { "FROM nativeEntry" in it }.toSet()
        assertTrue(chainReads.isNotEmpty())
        driver.runs.clear()

        val save = NativeAccountSave(a.manager, testNativeCrypto, a.clock, a.sessions)
        driver.recording = true
        runBlocking { save(a.accountId, NativeSave(listOf(NativeChange.NewItem(noteRow("Counted"))))).bind() }
        driver.recording = false
        val runs = driver.runs.toList()
        val entries = runs.count { NEW_ENTRY.containsMatchIn(it) }
        val rows = runs.count { it.startsWith("INSERT OR IGNORE INTO nativeOutbox") }
        assertTrue(entries >= 1)
        // B and C: two rows for each entry stored, and one read of when each was met.
        assertEquals(2 * entries, rows)
        assertTrue(runs.count { "FROM nativePeer" in it } <= 1, runs.toString())
        assertTrue(runs.none { it in chainReads }, runs.filter { it in chainReads }.toString())
        assertTrue(runs.none { "FROM nativeOutbox" in it && !it.startsWith("INSERT") }, runs.toString())
        assertTrue(listOf(b, c).all { a.outbox(it.device).isNotEmpty() })
    }

    @Test
    fun `a removal taken while a forced leave's add waits, after its link ended, waits for the add`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val events = Collections.synchronizedList(mutableListOf<String>())
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holding = AtomicBoolean(true)
        val slot = slotOf(a, b)
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot && holding.getAndSet(false)) {
                started.complete(Unit)
                // Past its last point of suspension: it ends whatever happens.
                withContext(NonCancellable) { gate.await() }
                events += "add ended"
            }
            null
        }
        a.saved(NativeChange.NewItem(noteRow("Forced")))
        // No grace runs out while the test runs: only the sync leaves.
        val timings = quick.copy(leaveGraceMs = 600_000L)
        val va = LinkedVault(a, mail.relay, timings = timings, queues = KeyguardRelayQueues { queue })
        try {
            val exchange = async { va.links.exchange(a.accountId) }
            started.await()
            // The vault locks: the link ends while the add waits.
            va.lock()
            val stateNumber = a.stateNumber()
            val removal = async {
                assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
                events += "removal returned"
            }
            eventually { a.stateNumber() > stateNumber }
            assertTrue(removal.isActive, events.toString())
            gate.complete(Unit)
            removal.await()
            assertEquals(listOf("add ended", "removal returned"), events.toList())
            assertFalse(exchange.await())
        } finally {
            gate.complete(Unit)
            va.close()
        }
    }

    @Test
    fun `a removal of this device taken while an add waits cancels it, and returns after it`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val events = Collections.synchronizedList(mutableListOf<String>())
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holding = AtomicBoolean(true)
        val slot = slotOf(a, b)
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot && holding.getAndSet(false)) {
                started.complete(Unit)
                try {
                    gate.await()
                    events += "add ended"
                } catch (e: CancellationException) {
                    events += "add cancelled"
                    throw e
                }
            }
            null
        }
        a.saved(NativeChange.NewItem(noteRow("Held")))
        LinkedVault(a, mail.relay, timings = quick, queues = KeyguardRelayQueues { queue }).use { va ->
            va.hold()
            started.await()
            // A removes itself: B stays active, A does not.
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(a.device))
            events += "removal returned"
            assertEquals(listOf("add cancelled", "removal returned"), events.toList())
            assertTrue(mail.slot(a, b).isEmpty())
        }
    }

    @Test
    fun `the state is checked before each add of a leave, not once`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // Two entries that need an item each.
        a.saved(NativeChange.NewItem(noteRow("First", notes = "x".repeat(120_000))))
        a.saved(NativeChange.NewItem(noteRow("Second", notes = "y".repeat(120_000))))
        val purged = noteRow("Purged")
        a.saved(NativeChange.NewItem(purged))
        val held = a.heldStatements()
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            val checks = AtomicInteger()
            // After the first add, before the check of the second: the state moves on.
            va.links.leave.beforeAddCheck = { _, _ ->
                if (checks.incrementAndGet() == 2) {
                    assertIs<NativeHostAnswer.Signed>(a.purge(listOf(a.read(purged.cipherId))))
                }
            }
            va.hold()
            // The second add's check found the state moved on: what was made is dropped.
            eventually { va.links.leave.dropped.value == 1 }
            val purge = (a.heldStatements() - held).single()
            eventually { a.outbox(b).isEmpty() && mail.opened(a, b).any { purge in it.statementIds(a) } }
            assertEquals(mail.slot(a, b).size, va.links.leave.left.value)
        }
    }

    @Test
    fun `a queue too small for a removal leaves the notice pending until a compatible relay`() = realTime {
        val limited = tinyMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
        LinkedVault(a, limited.relay, timings = quick).use { va ->
            va.hold()
            eventually { va.link() != null }
            assertTrue(!va.links.leave.leaveDue(a.accountId))
            assertTrue(a.outbox(b).isNotEmpty())
            assertTrue(limited.slot(a, b).isEmpty())
            assertTrue(a.accountId in va.links.leave.limitedAccounts.value)
        }
        val other = TestMail()
        LinkedVault(a, other.relay, timings = quick).use { va ->
            va.hold()
            eventually { other.slot(a, b).isNotEmpty() && a.outbox(b).isEmpty() }
        }
    }

    @Test
    fun `a relay's too large replans with smaller items`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val slot = slotOf(a, b)
        val attempts = AtomicInteger()
        // A proxy in front of the relay takes less than an item.
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot && attempts.getAndIncrement() == 0) RelayQueueResult.TooLarge() else null
        }
        val timings = quick.copy(leaveRetryMs = 300L, leaveRetryMaxMs = 1_000L)
        repeat(4) { a.saved(NativeChange.NewItem(noteRow("Kept $it", notes = "x".repeat(8_000)))) }
        LinkedVault(a, mail.relay, timings = timings, queues = KeyguardRelayQueues { queue }).use { va ->
            va.hold()
            eventually { a.outbox(b).isEmpty() && mail.opened(a, b).sumOf { it.entries.size } == 4 }
            val received = mail.opened(a, b).flatMap { it.entries }
            assertEquals(4, received.map { it.header }.distinct().size)
            assertTrue(mail.opened(a, b).count { it.entries.isNotEmpty() } >= 2)
            assertEquals(mail.slot(a, b).size + 1, attempts.get())
        }
    }

    @Test
    fun `the back-off waits a relay's word, held to at least a minute and at most its own ceiling`() {
        // The relay says nothing: the back-off doubles up to its ceiling.
        assertEquals(300_000L, leaveBackOff(null, null, 300_000L, 3_600_000L).waitMs)
        assertEquals(600_000L, leaveBackOff(300_000L, null, 300_000L, 3_600_000L).waitMs)
        assertEquals(3_600_000L, leaveBackOff(3_600_000L, null, 300_000L, 3_600_000L).waitMs)
        // `Retry-After: 0` does not turn it off: a minute.
        assertEquals(NATIVE_RETRY_AFTER_FLOOR_MS, leaveBackOff(null, 0L, 300_000L, 3_600_000L).waitMs)
        assertEquals(NATIVE_RETRY_AFTER_FLOOR_MS, leaveBackOff(null, -5L, 300_000L, 3_600_000L).waitMs)
        // Sooner than the back-off: the relay's word.
        assertEquals(120_000L, leaveBackOff(null, 120L, 300_000L, 3_600_000L).waitMs)
        // Later: the relay's word too, up to the ceiling; a value that would overflow, too.
        assertEquals(900_000L, leaveBackOff(null, 900L, 300_000L, 3_600_000L).waitMs)
        assertEquals(3_600_000L, leaveBackOff(null, 86_400L, 300_000L, 3_600_000L).waitMs)
        assertEquals(3_600_000L, leaveBackOff(null, Long.MAX_VALUE, 300_000L, 3_600_000L).waitMs)
        assertEquals(3_600_000L, leaveBackOff(3_600_000L, Long.MAX_VALUE / 2, 300_000L, 3_600_000L).waitMs)
        // The pause that doubles is the back-off's, whatever the relay said.
        assertEquals(600_000L, leaveBackOff(300_000L, 0L, 300_000L, 3_600_000L).delayMs)
    }

    @Test
    fun `a relay that kept no queue slots on one connection is left to on the next`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val slot = slotOf(a, b)
        val attempts = AtomicInteger()
        // A relay put back a version: it answers that it keeps no queue slots, once.
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot && attempts.getAndIncrement() == 0) RelayQueueResult.Unsupported else null
        }
        a.saved(NativeChange.NewItem(noteRow("After a reconnect")))
        LinkedVault(a, mail.relay, timings = quick, queues = KeyguardRelayQueues { queue }).use { va ->
            va.hold()
            eventually { attempts.get() == 1 }
            assertTrue(a.outbox(b).isNotEmpty())
            // And forward again: a new connection, whose welcome offers the kind.
            va.wireOf().dropAll()
            eventually { mail.opened(a, b).any { it.entries.isNotEmpty() } && a.outbox(b).isEmpty() }
        }
    }

    @Test
    fun `an add whose answer was lost is found in the slot, and not added again`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val slot = slotOf(a, b)
        val adds = AtomicInteger()
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun add(
                ref: RelayQueueRef,
                body: ByteArray,
                ttlSeconds: Long?,
            ): RelayQueueResult<RelayQueueAdded> {
                val stored = mail.mailbox.add(ref, body, ttlSeconds)
                if (ref.slot != slot) return stored
                // The relay took it; its answer is lost on the way back.
                return if (adds.getAndIncrement() == 0) RelayQueueResult.Failed(RelayMailboxError.NETWORK) else stored
            }
        }
        val timings = quick.copy(leaveRetryMs = 300L, leaveRetryMaxMs = 1_000L)
        a.saved(NativeChange.NewItem(noteRow("Once")))
        LinkedVault(a, mail.relay, timings = timings, queues = KeyguardRelayQueues { queue }).use { va ->
            va.hold()
            eventually { a.outbox(b).isEmpty() }
            assertEquals(1, adds.get())
            assertEquals(1, mail.slot(a, b).size)
            assertEquals(1, va.links.leave.left.value)
        }
    }

    @Test
    fun `a device is told its ends again a day after it was told, after a round, unchanged`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        LinkedVault(b, mail.relay, timings = quick.copy(mailboxPollMs = 200L)).use { vb ->
            vb.hold()
            eventually { mail.slot(b, a).isNotEmpty() }
            val told = mail.opened(b, a).first()
            assertFalse(told.ends.isEmpty)
            // The relay lets it expire while A is away; nothing of B changes.
            mail.slot(b, a).forEach { mail.mailbox.delete(RelayQueueRef(mail.ticket, slotOf(b, a)), it.entry) }
            b.now += 1.days
            eventually { mail.slot(b, a).isNotEmpty() }
            assertEquals(told.ends, mail.opened(b, a).single().ends)
        }
    }

    @Test
    fun `a leave that holds nothing but unchanged ends is not left`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // Too large for an item: it goes by session, and the leave holds A's ends alone.
        a.saved(NativeChange.NewItem(noteRow("Large", notes = "x".repeat(210_000))))
        val rows = a.locked { NativeOutbox(it, a.accountId).rows(b.device) }
        assertTrue(rows.entries.isNotEmpty())
        LinkedVault(a, mail.relay, timings = quick).use { va ->
            va.hold()
            eventually { a.outbox(b).isEmpty() && mail.slot(a, b).isNotEmpty() }
            val left = va.links.leave.left.value
            assertTrue(mail.opened(a, b).all { it.entries.isEmpty() && !it.ends.isEmpty })
            // B's ends show it lacks the entry again: its row is written again, A's ends unchanged.
            val made = AtomicBoolean(false)
            va.links.leave.beforeCheck = { _, _ -> made.set(true) }
            a.locked { database ->
                database.transaction {
                    NativeOutbox(database, a.accountId).add(b.device, rows, TEST_NOW.toEpochMilliseconds())
                }
            }
            a.sessions.changed(a.accountId)
            eventually { a.outbox(b).isEmpty() }
            assertFalse(made.get())
            assertEquals(left, va.links.leave.left.value)
        }
    }

    @Test
    fun `a device that is not active gets rows only of what it may be handed`() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val held = a.heldStatements()
        assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
        val removal = (a.heldStatements() - held).single()
        val rows = a.locked { NativeOutbox(it, a.accountId).rows(b.device) }
        assertTrue(removal in rows.statements, rows.toString())
        // A save: an entry, which B may not be handed. No row.
        a.saved(NativeChange.NewItem(noteRow("After the removal")))
        assertEquals(rows, a.locked { NativeOutbox(it, a.accountId).rows(b.device) })
    }

    @Test
    fun `a sync of a held link runs a round of its own`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // No round by the poll while the test runs.
        LinkedVault(b, mail.relay, timings = quick.copy(mailboxPollMs = 600_000L)).use { vb ->
            vb.hold()
            eventually { vb.link() != null }
            assertEquals(NativeFetchRound(), assertNotNull(vb.link()).awaitFirstRound())
            val item = noteRow("After the first round")
            a.saved(NativeChange.NewItem(item))
            mail.put(a, b, leftItems(a, b))
            assertTrue(vb.links.exchange(b.accountId))
            assertEquals("After the first round", b.nameOf(item.cipherId))
        }
    }

    @Test
    fun `a sync leaves what is due turn after turn`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("Behind the rest")
        a.saved(NativeChange.NewItem(item))
        // Older rows than a leave reads at once, of nothing A holds: they go, and are not left.
        a.locked { database ->
            database.transaction {
                val outbox = NativeOutbox(database, a.accountId)
                repeat(NATIVE_LEAVE_ROWS + 88) { index ->
                    val at = (TEST_NOW - 1.days).toEpochMilliseconds() + index
                    outbox.add(b.device, NativeOutboxKind.ENTRY, randomId(), at)
                }
            }
        }
        // No grace runs out while the test runs: only the sync leaves.
        LinkedVault(a, mail.relay, timings = quick.copy(leaveGraceMs = 600_000L)).use { va ->
            va.links.exchange(a.accountId)
            assertTrue(a.outbox(b).isEmpty())
            assertTrue(mail.opened(a, b).any { it.entries.isNotEmpty() })
        }
    }

    @Test
    fun `a full slot for an offline device leaves the exchange with an online peer settled`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val item = noteRow("For both")
        a.saved(NativeChange.NewItem(item))
        val slot = slotOf(a, c)
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot) RelayQueueResult.SlotFull(retryAfterSeconds = null) else null
        }
        LinkedVault(b, mail.relay).use { vb ->
            vb.hold()
            eventually { vb.wireOf().joins.get() >= 2 }
            LinkedVault(a, mail.relay, queues = KeyguardRelayQueues { queue }).use { va ->
                val result = va.links.exchangeResult(a.accountId)
                assertTrue(result.done)
                assertTrue(assertNotNull(result.mailbox).incomplete)
                assertTrue(a.outbox(c).isNotEmpty())
                eventually { b.nameOf(item.cipherId) == "For both" }
            }
        }
    }

    @Test
    fun `new mail counts even when the outgoing slot is full`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val fromB = noteRow("From B")
        b.saved(NativeChange.NewItem(fromB))
        mail.put(b, a, leftItems(b, a))
        a.saved(NativeChange.NewItem(noteRow("For B")))
        val slot = slotOf(a, b)
        val queue = AddsQueue(mail.mailbox) { ref, _ ->
            if (ref.slot == slot) RelayQueueResult.SlotFull(retryAfterSeconds = null) else null
        }
        LinkedVault(a, mail.relay, timings = quick, queues = KeyguardRelayQueues { queue }).use { va ->
            assertTrue(va.links.exchange(a.accountId))
            assertEquals("From B", a.nameOf(fromB.cipherId))
            assertTrue(a.outbox(b).isNotEmpty())
        }
    }

    // ------------------------------------------------------------------------ support

    private fun randomId(): Id = Id.of(Random.nextBytes(32))

    private companion object {
        /** The statement that stores a header. */
        val NEW_ENTRY = Regex("^INSERT INTO nativeEntry\\s*\\(")
    }

    private fun SyncDevice.outbox(receiver: SyncDevice): List<String> = outbox(receiver.device)

    private fun SyncDevice.outboxCount(): Int =
        rows("SELECT count(*) FROM nativeOutbox WHERE accountId = ?", 1).single().toInt()

    private fun SyncDevice.heldStatements(): Set<Id> = locked { store().statements().statements.keys }

    private suspend fun SyncDevice.notesOf(cipherId: String): String? =
        manager.mutate("test") { cipher(cipherId)?.data_?.notes }.bind()

    /** The ids of the statements of this bundle, as [device] reads them. */
    private fun Bundle.statementIds(device: SyncDevice): Set<Id> = statements.mapTo(HashSet()) { bytes ->
        assertIs<Read.Ok<StatementObject>>(Statements(device.primitives).read(bytes.toByteArray())).value.id
    }

    /**
     * TEST ONLY: the queue slots of [inner], where [onAdd] may hold an add, or answer it: given
     * the add and how many adds came before, it answers, or returns null to let it through.
     */
    private class AddsQueue(
        private val inner: RelayMailboxQueue,
        private val onAdd: suspend (ref: RelayQueueRef, index: Int) -> RelayQueueResult<RelayQueueAdded>?,
    ) : RelayMailboxQueue {
        private val adds = AtomicInteger()

        override suspend fun add(
            ref: RelayQueueRef,
            body: ByteArray,
            ttlSeconds: Long?,
        ): RelayQueueResult<RelayQueueAdded> = onAdd(ref, adds.getAndIncrement()) ?: inner.add(ref, body, ttlSeconds)

        override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> = inner.list(ref)

        override suspend fun fetch(
            ref: RelayQueueRef,
            entry: String,
            maxBytes: Int,
        ): RelayQueueResult<RelayQueueItem> = inner.fetch(ref, entry, maxBytes)

        override suspend fun delete(
            ref: RelayQueueRef,
            entry: String,
        ): RelayQueueResult<Unit> = inner.delete(ref, entry)
    }

    /** TEST ONLY: a driver that records the SQL of each statement it runs while [recording]. */
    private class CountingDriver(private val inner: SqlDriver) : SqlDriver by inner {
        @Volatile
        var recording = false

        val runs: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            if (recording) runs += sql.trim()
            return inner.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            if (recording) runs += sql.trim()
            return inner.execute(identifier, sql, parameters, binders)
        }
    }
}
