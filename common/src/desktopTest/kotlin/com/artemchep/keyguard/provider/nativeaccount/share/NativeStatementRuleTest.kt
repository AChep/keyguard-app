package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.session.CloseWhy
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueAdded
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueItem
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.awaitSynced
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.HeldWriteStream
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeKeptPeersListener
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.assertSynced
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.slotOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A statement taken stops what was made before it: in a
 * shareable account, the transaction that stores a statement closes every session that has
 * given its writer frames not written yet, and cancels every add to the relay's queue under way;
 * the operation returns once each of those writers ended. A session with nothing waiting stays
 * open. Private accounts are unaffected. A peer that leaves the rooms is not removed.
 */
@Suppress("TooManyFunctions") // One test for each part of the rule.
class NativeStatementRuleTest {
    @Test
    fun `a statement taken while frames wait for a session's writer closes it, and none of them is written`() =
        statementWhileWriteHeld(nonCancellable = false)

    @Test
    fun `a statement returns only once a write that takes no cancellation is over, and nothing goes after`() =
        statementWhileWriteHeld(nonCancellable = true)

    /**
     * H1's writer toward H2 holds a frame of a save; H1 makes a collection meanwhile, through the
     * app's command. The session closes as restated in that command's transaction, and it
     * returns once the writer ended: nothing more reaches the stream after it returned.
     */
    private fun statementWhileWriteHeld(nonCancellable: Boolean) = realTime {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val family = h1.hostCreate("Family")
        settle(listOf(h1, h2))
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a, nonCancellable = nonCancellable)
        val running = RunningLink(h1, h2, link)
        running.jobs += launch { running.ends[h1.name] = h1.sessions.run(h1.accountId, h2.device, held) }
        running.jobs += launch { running.ends[h2.name] = h2.sessions.run(h2.accountId, h1.device, link.b) }
        try {
            awaitQuiet(counter, running)
            held.hold()
            val item = noteRow("Held in the write")
            h1.saved(NativeChange.NewItem(item, family.toString()))
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val before = link.a.written.get()
            val stateNumber = h1.stateNumber()
            val statement = async(Dispatchers.Default) {
                h1.commandNow { db, seed, now, after ->
                    createCollection(db, h1.accountId, "Work", seed, now, after)
                }
            }
            if (nonCancellable) {
                // The transaction is over, and the command does not return while the write is held.
                eventually { h1.stateNumber() > stateNumber }
                h1.manager.mutate("after the statement") { }.bind()
                assertNull(withTimeoutOrNull(HELD_MILLIS) { statement.await() }, "It returned while a write was held.")
                held.release()
            }
            assertIs<NativeHostAnswer.Signed>(withTimeout(WAIT_MILLIS) { statement.await() })
            val atReturn = link.a.written.get()
            assertEquals(if (nonCancellable) before + 1 else before, atReturn)
            held.release()
            awaitQuiet(counter)
            assertEquals(atReturn, link.a.written.get(), "H1 wrote to the stream after the statement returned.")
            assertFalse(h1.sessions.isOpen(h1.accountId, h2.device))
            withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
            assertEquals(NativeSessionEnd.Restated, running.ends[h1.name])
            // A session of the state as it is brings both.
            running.jobs.forEach { it.cancelAndJoin() }
            settle(listOf(h1, h2))
            assertSynced(h1, h2)
            assertNotNull(h2.cipher(item.cipherId))
        } finally {
            held.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a command that refuses after it signed closes no session that has frames waiting`() = realTime {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val family = h1.hostCreate("Family")
        settle(listOf(h1, h2))
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a)
        val running = RunningLink(h1, h2, link)
        running.jobs += launch { running.ends[h1.name] = h1.sessions.run(h1.accountId, h2.device, held) }
        running.jobs += launch { running.ends[h2.name] = h2.sessions.run(h2.accountId, h1.device, link.b) }
        try {
            awaitQuiet(counter, running)
            held.hold()
            val item = noteRow("Held in the write")
            h1.saved(NativeChange.NewItem(item, family.toString()))
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val stateNumber = h1.stateNumber()
            // The collection's `create` is signed and taken; then its name, too large for a
            // payload, is refused by the save that ends the command: everything rolls back.
            val answer = h1.commandNow { db, seed, now, after ->
                createCollection(db, h1.accountId, "x".repeat(OBJECT_LIMIT), seed, now, after)
            }
            assertEquals(NativeHostAnswer.Refused(null), answer)
            assertEquals(stateNumber, h1.stateNumber())
            assertTrue(h1.sessions.isOpen(h1.accountId, h2.device), "A statement never stored closed the session.")
            held.release()
            eventually { h2.cipher(item.cipherId) != null }
            assertTrue(h1.sessions.isOpen(h1.accountId, h2.device))
            assertNull(running.ends[h1.name])
        } finally {
            held.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `a session with nothing waiting stays open when a statement is taken, and is told of it`() = realTime {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        settle(listOf(h1, h2))
        val counter = AtomicLong()
        val running = link(h1, h2, counter)
        try {
            awaitQuiet(counter, running)
            val started = h1.sessions.started(h1.accountId)
            val family = h1.hostCreate("Family")
            assertTrue(h1.sessions.isOpen(h1.accountId, h2.device))
            awaitQuiet(counter, running)
            assertTrue(h1.sessions.isOpen(h1.accountId, h2.device))
            assertTrue(h2.sessions.isOpen(h2.accountId, h1.device))
            assertEquals(started, h1.sessions.started(h1.accountId))
            assertTrue(family in h2.state().collections)
        } finally {
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `in a private account a statement taken while frames wait closes nothing, and they go`() = realTime {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a)
        val running = RunningLink(a, b, link)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, held) }
        running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        try {
            awaitQuiet(counter, running)
            val gone = noteRow("Deleted for good")
            a.saved(NativeChange.NewItem(gone))
            awaitQuiet(counter, running)
            held.hold()
            val item = noteRow("Held in the write")
            a.saved(NativeChange.NewItem(item))
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val purge = a.command { db, seed, now, after ->
                purge(db, a.accountId, listOf(a.read(gone.cipherId)), seed, now, after = after)
            }
            assertIs<NativeHostAnswer.Signed>(purge)
            assertTrue(a.sessions.isOpen(a.accountId, b.device), "A private account's session stays open.")
            held.release()
            awaitQuiet(counter, running)
            assertNotNull(b.cipher(item.cipherId))
            assertNull(b.cipher(gone.cipherId))
            assertTrue(a.sessions.isOpen(a.accountId, b.device))
        } finally {
            held.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    @OptIn(InternalForInheritanceCoroutinesApi::class) // Count joins on a real job without a production hook.
    fun `overlapping removals each join a writer reported by both callbacks once`() = realTime {
        val host = shareableHost()
        val release = CompletableDeferred<Unit>()
        val held = launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { release.await() }
        }
        val reports = AtomicInteger()
        val joins = AtomicInteger()
        val writer = object : Job by held {
            override suspend fun join() {
                joins.incrementAndGet()
                held.join()
            }
        }
        // A removal in a shareable account can stop the same add for both reasons.
        val remove = host.sessions.addKeptListener(object : NativeKeptPeersListener {
            override fun kept(
                accountId: String,
                kept: Set<Id>,
                active: Set<Id>,
            ): Job {
                reports.incrementAndGet()
                writer.cancel()
                return writer
            }

            override fun statementTaken(accountId: String): Job = writer.also { reports.incrementAndGet() }
        })
        try {
            // Run each operation up to its first suspension, the join outside the lock.
            val operations = List(2) {
                async(start = CoroutineStart.UNDISPATCHED) {
                    host.sessions.takingRemovals { removals ->
                        host.locked { database -> removals.statementsTaken(database, host.store(), host.now) }
                    }
                }
            }
            assertEquals(4, reports.get())
            assertTrue(held.isCancelled)
            assertTrue(operations.all { it.isActive })
            assertEquals(2, joins.get())
            release.complete(Unit)
            operations.forEach { it.await() }
            assertEquals(2, joins.get())
        } finally {
            release.complete(Unit)
            remove()
        }
    }

    @Test
    fun `overlapping removals both wait for a cancelled mailbox add to finish`() = realTime {
        val mail = TestMail()
        val host = shareableHost()
        val peer = pairDevice(host, "Peer")
        val family = host.hostCreate("Family")
        settle(listOf(host, peer))
        val started = CompletableDeferred<Unit>()
        val stopping = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val queue = HeldAdds(mail.mailbox) {
            if (started.complete(Unit)) {
                try {
                    awaitCancellation()
                } finally {
                    stopping.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
            }
        }
        host.saved(NativeChange.NewItem(noteRow("Held"), family.toString()))
        LinkedVault(host, mail.relay, timings = QUICK, queues = KeyguardRelayQueues { queue }).use { vault ->
            vault.hold()
            withTimeout(WAIT_MILLIS) { started.await() }
            try {
                val first = async { host.hostRemoveNow(RemovalTarget.DeviceCut(peer.device)) }
                withTimeout(WAIT_MILLIS) { stopping.await() }
                // A second transaction sees the same removal while the first waits outside its lock.
                val second = async(start = CoroutineStart.UNDISPATCHED) {
                    host.sessions.takingRemovals { removals ->
                        host.locked { database -> removals.statementsTaken(database, host.store(), host.now) }
                    }
                }
                assertTrue(first.isActive)
                assertTrue(second.isActive)
                release.complete(Unit)
                first.await()
                second.await()
            } finally {
                release.complete(Unit)
            }
        }
    }

    @Test
    fun `an add to the relay's queue under way is cancelled by any statement, whoever it is for`() = realTime {
        val mail = TestMail()
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val family = h1.hostCreate("Family")
        settle(listOf(h1, h2))
        val events = Collections.synchronizedList(mutableListOf<String>())
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val holding = AtomicBoolean(true)
        val slot = slotOf(h1, h2)
        val queue = HeldAdds(mail.mailbox) { ref ->
            if (ref.slot == slot && holding.getAndSet(false)) {
                started.complete(Unit)
                try {
                    gate.await()
                } catch (e: CancellationException) {
                    events += "add cancelled"
                    throw e
                }
            }
        }
        // H2 is not online: what H1 saves is left for it.
        h1.saved(NativeChange.NewItem(noteRow("Left for H2"), family.toString()))
        LinkedVault(h1, mail.relay, timings = QUICK, queues = KeyguardRelayQueues { queue }).use { vault ->
            vault.hold()
            withTimeout(WAIT_MILLIS) { started.await() }
            // A statement that removes nobody: H2 stays active and kept.
            val work = assertIs<NativeHostAnswer.Signed>(
                h1.commandNow { db, seed, now, after ->
                    createCollection(db, h1.accountId, "Work", seed, now, after)
                },
            ).statements
            events += "statement returned"
            assertEquals(listOf("add cancelled", "statement returned"), events.toList())
            // Made again from the state as it is: the item that replaced it holds the new statement.
            eventually { h1.outbox(h2.device).isEmpty() && leftStatements(mail, h1, h2).containsAll(work) }
        }
    }

    @Test
    fun `a statement taken from a mailbox item closes a session that has frames waiting`() = realTime {
        val mail = TestMail()
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val h3 = pairDevice(h1, "H3")
        val family = h1.hostCreate("Family")
        settle(listOf(h1, h2, h3))
        // H3 signs a statement while away from H1, and leaves it for H1.
        val work = h3.hostCreate("Work")
        mail.put(h3, h1, leftItems(h3, h1))
        whileWriteHeld(h1, h2, family) {
            val round = NativeMailboxFetch(h1.manager, h1.primitives, h1.sessions, h1.clock)
                .round(h1.accountId, mail.mailbox, mail.ticket, mail.limits)
            assertTrue(round.changed, "$round")
            assertTrue(work in h1.state().collections)
        }
    }

    @Test
    fun `a session whose own writer has frames waiting closes when it takes a statement from its peer`() = realTime {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val family = h1.hostCreate("Family")
        settle(listOf(h1, h2))
        whileWriteHeld(h1, h2, family) { running ->
            // H2 makes a collection: its session hands the statement to H1, whose own writer holds frames.
            val work = h2.hostCreate("Work")
            withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
            assertTrue(work in h1.state().collections)
        }
    }

    /**
     * Runs a session between [a] and [b] whose writes of [a] wait once a save of [a] in
     * [collection] is given; then [block], which has [a] take a statement and returns once that
     * operation returned. Nothing more reached the stream by then, nor after, and the session
     * closes as restated.
     */
    private suspend fun kotlinx.coroutines.CoroutineScope.whileWriteHeld(
        a: com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice,
        b: com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice,
        collection: com.artemchep.keyguard.feature.nativeaccount.model.Id,
        block: suspend (RunningLink) -> Unit,
    ) {
        val counter = AtomicLong()
        val link = MemoryLink(counter = counter)
        val held = HeldWriteStream(link.a)
        val running = RunningLink(a, b, link)
        running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, held) }
        running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
        try {
            awaitQuiet(counter, running)
            held.hold()
            a.saved(NativeChange.NewItem(noteRow("Held in the write"), collection.toString()))
            withTimeout(WAIT_MILLIS) { held.held.first { it > 0 } }
            val before = link.a.written.get()
            block(running)
            val atReturn = link.a.written.get()
            assertEquals(before, atReturn, "${a.name} wrote to the stream before the statement returned.")
            held.release()
            awaitQuiet(counter)
            assertEquals(atReturn, link.a.written.get(), "${a.name} wrote to the stream after the statement returned.")
            withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
            assertEquals(NativeSessionEnd.Restated, running.ends[a.name])
        } finally {
            held.release()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    private fun statementId(
        device: com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice,
        bytes: ByteArray,
    ): com.artemchep.keyguard.feature.nativeaccount.model.Id = assertIs<
        com.artemchep.keyguard.feature.nativeaccount.codec.Read.Ok<
            com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject,
            >,
        >(com.artemchep.keyguard.feature.nativeaccount.codec.Statements(device.primitives).read(bytes)).value.id

    /** The ids of the statements in the items [giver] left [receiver], each opened as the receiver opens it. */
    private fun leftStatements(
        mail: TestMail,
        giver: com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice,
        receiver: com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice,
    ): Set<com.artemchep.keyguard.feature.nativeaccount.model.Id> = mail.opened(giver, receiver)
        .flatMap { it.statements }
        .mapTo(HashSet()) { statementId(giver, it.toByteArray()) }

    @Test
    fun `a peer that leaves the rooms and stays active ends as not kept, never as removed`() = realTime {
        val h1 = shareableHost("H1")
        val family = h1.hostCreate("Family")
        val work = h1.hostCreate("Work")
        val ann = inviteGuest(h1, "Ann")
        val cy = inviteGuest(h1, "Cy")
        h1.hostGrant(family, ann.person, GrantLevel.Edit)
        h1.hostGrant(work, cy.person, GrantLevel.Edit)
        // Cy may view Family too: Ann's and Cy's devices are in its ring, and keep each other.
        val view = h1.hostGrant(family, cy.person, GrantLevel.View)
        settle(listOf(h1, ann, cy))
        val counter = AtomicLong()
        val running = link(ann, cy, counter)
        try {
            awaitQuiet(counter, running)
            assertTrue(ann.sessions.isOpen(ann.accountId, cy.device))
            // The host revokes Cy's view; Ann's device takes it from the host. Cy stays active.
            h1.hostRemove(RemovalTarget.Revoke(view))
            handOver(h1, ann)
            withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
            assertEquals(NativeSessionEnd.NotKept, running.ends[ann.name])
            assertTrue(cy.device in ann.state().devices.filterValues { it.active }.keys)
            // A session that opens now ends as not kept at once, on Ann's side.
            running.jobs.forEach { it.cancelAndJoin() }
            val again = link(ann, cy, counter)
            withTimeout(WAIT_MILLIS) { again.jobs.first().join() }
            assertEquals(NativeSessionEnd.NotKept, again.ends[ann.name])
            assertTrue(again.ends.values.none { it == NativeSessionEnd.Closed(CloseWhy.Removed) })
            again.jobs.forEach { it.cancelAndJoin() }
        } finally {
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `two devices that each hold statements the other lacks close each other's sessions a few times, then sync`() =
        realTime {
            val h1 = shareableHost("H1")
            val h2 = pairDevice(h1, "H2")
            settle(listOf(h1, h2))
            // Each makes what the other lacks, with items in it: their sessions carry statements and entries.
            repeat(STATEMENTS) { index ->
                val one = h1.hostCreate("One $index")
                h1.saved(NativeChange.NewItem(noteRow("One $index"), one.toString()))
                val two = h2.hostCreate("Two $index")
                h2.saved(NativeChange.NewItem(noteRow("Two $index"), two.toString()))
            }
            // The first session: H1's writes past its Hello and Ends wait, so that what it hands
            // H2 waits for its writer when H2's statements arrive. Then sessions as they come.
            var sessions = 0
            var restated = 0
            while (h1.synced() != h2.synced()) {
                check(sessions < SESSIONS_LIMIT) { "They did not sync in $sessions sessions." }
                sessions += 1
                val counter = AtomicLong()
                val link = MemoryLink(counter = counter)
                val first = sessions == 1
                val aEnd = if (first) HoldingAfter(link.a, FIRST_WRITES) else link.a
                val running = RunningLink(h1, h2, link)
                running.jobs += launch { running.ends[h1.name] = h1.sessions.run(h1.accountId, h2.device, aEnd) }
                running.jobs += launch { running.ends[h2.name] = h2.sessions.run(h2.accountId, h1.device, link.b) }
                if (first) {
                    withTimeout(WAIT_MILLIS) { running.jobs.first().join() }
                    assertEquals(NativeSessionEnd.Restated, running.ends[h1.name])
                } else {
                    awaitQuiet(counter, running)
                }
                link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
                restated += running.ends.values.count { it == NativeSessionEnd.Restated }
            }
            assertSynced(h1, h2)
            println("Two devices that each lacked the other's statements synced in $sessions sessions; ")
            println("$restated sides restated.")
            assertTrue(sessions <= SESSIONS_FEW, "$sessions sessions, $restated of their sides restated.")
        }

    @Test
    fun `an account at rest opens no session again and again`() = realTime {
        val mail = TestMail()
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val family = h1.hostCreate("Family")
        h1.saved(NativeChange.NewItem(noteRow("At rest"), family.toString()))
        LinkedVault(h1, mail.relay, timings = QUICK).use { v1 ->
            LinkedVault(h2, mail.relay, timings = QUICK).use { v2 ->
                v1.hold()
                v2.hold()
                awaitSynced(h1, h2)
                eventually {
                    h1.sessions.isOpen(h1.accountId, h2.device) && h2.sessions.isOpen(h2.accountId, h1.device)
                }
                val link1 = assertNotNull(v1.link())
                val started = h1.sessions.started(h1.accountId) to h2.sessions.started(h2.accountId)
                // Two rounds of the mailbox each, and a statement taken by both: no session again.
                repeat(2) { link1.awaitRound() }
                h1.hostCreate("Work")
                awaitSynced(h1, h2)
                repeat(2) { assertNotNull(v2.link()).awaitRound() }
                val now = h1.sessions.started(h1.accountId) to h2.sessions.started(h2.accountId)
                assertTrue(
                    now.first - started.first <= 1 && now.second - started.second <= 1,
                    "Sessions started at rest: $started, then $now.",
                )
            }
        }
    }

    // ------------------------------------------------------------------------ support

    /** TEST ONLY: a stream whose writes after the first [count] wait, as a link that stops draining. */
    private class HoldingAfter(
        private val inner: ByteStream,
        private val count: Int,
    ) : ByteStream by inner {
        private val written = AtomicLong()

        override suspend fun write(bytes: ByteArray) {
            if (written.incrementAndGet() > count) awaitCancellation()
            inner.write(bytes)
        }
    }

    /** TEST ONLY: the queue slots of [inner], where [onAdd] may hold an add before it goes through. */
    private class HeldAdds(
        private val inner: RelayMailboxQueue,
        private val onAdd: suspend (ref: RelayQueueRef) -> Unit,
    ) : RelayMailboxQueue {
        override suspend fun add(
            ref: RelayQueueRef,
            body: ByteArray,
            ttlSeconds: Long?,
        ): RelayQueueResult<RelayQueueAdded> {
            onAdd(ref)
            return inner.add(ref, body, ttlSeconds)
        }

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

    private companion object {
        val QUICK = com.artemchep.keyguard.provider.nativeaccount.link.FAST_LINK_TIMINGS.copy(leaveGraceMs = 200L)

        const val WAIT_MILLIS = 30_000L

        /** How long a test looks for what must not come: a command that returns while a write is held. */
        const val HELD_MILLIS = 500L

        /** H1's Hello and its Ends: what it writes before its writes wait. */
        const val FIRST_WRITES = 2

        const val STATEMENTS = 3

        /** The sessions two devices that each hold what the other lacks take at most, "a few". */
        const val SESSIONS_FEW = 4

        const val SESSIONS_LIMIT = 12
    }
}
