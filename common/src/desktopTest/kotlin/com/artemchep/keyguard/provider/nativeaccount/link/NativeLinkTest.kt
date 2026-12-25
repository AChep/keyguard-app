package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.session.KeyguardSessionTestGroup
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.RelayHub
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.isDraining
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The links of native accounts on the relay of the linked-devices tests, through its real socket
 * path, with the relay's forwarding as the transport and each device on a real database of its
 * own: items move between the devices of one person, the set of
 * peers changes while they run, a link comes back after losses, the vault's lock closes it, a
 * sync of one account ends, and the relay can link no two accounts.
 */
// One function per scenario.
@Suppress("TooManyFunctions")
class NativeLinkTest {
    @Test
    fun `a cancelled waiter cannot let the next link open during a previous close`() = realTime {
        val device = firstDevice()
        val closing = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val vault = LinkedVault(device, TestRelay(), beforeClose = {
            closing.complete(Unit)
            release.await(10, TimeUnit.SECONDS)
        })
        try {
            val first = vault.hold()
            eventually { vault.opened[device.accountId] == 1 }
            first.cancelAndJoin()
            closing.await()
            val middle = vault.hold()
            eventually { vault.link() != null }
            middle.cancelAndJoin()
            vault.hold()
            eventually { vault.link() != null }
            delay(250L)
            assertEquals(1, vault.opened[device.accountId])
            release.countDown()
            eventually { vault.opened[device.accountId] == 2 }
        } finally {
            release.countDown()
            vault.close()
        }
    }

    @Test
    fun `losing the last peer before the first join ends the settlement wait`() = realTime {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val vault = LinkedVault(a, TestRelay().apply { reachable = false })
        try {
            vault.hold()
            eventually { vault.link()?.peers?.contains(b.device) == true }
            val link = assertNotNull(vault.link())
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { link.awaitSettled() }
            assertTrue(waiting.isActive)
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
            assertFalse(withTimeout(5_000L) { waiting.await() })
        } finally {
            vault.close()
        }
    }

    @Test
    fun `two and three devices sync what each makes and edits, and each equals its rebuild`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val vaults = listOf(a, b, c).map { LinkedVault(it, relay) }
        try {
            // Two devices first.
            vaults.take(2).forEach { it.hold() }
            val one = noteRow("One")
            a.saved(NativeChange.NewItem(one))
            eventually { b.nameOf(one.cipherId) == "One" }
            b.saved(NativeChange.Parts(one.cipherId, listOf(NativePartChange.Set("/name", text("One on B")))))
            val two = noteRow("Two")
            b.saved(NativeChange.NewItem(two))
            eventually { a.nameOf(one.cipherId) == "One on B" && a.nameOf(two.cipherId) == "Two" }

            // The third comes, and each edits.
            vaults[2].hold()
            val three = noteRow("Three")
            c.saved(NativeChange.NewItem(three))
            a.saved(NativeChange.Parts(two.cipherId, listOf(NativePartChange.Set("/name", text("Two on A")))))
            // C edits an item it must have received first.
            eventually { c.nameOf(one.cipherId) == "One on B" }
            c.saved(NativeChange.Parts(one.cipherId, listOf(NativePartChange.Set("/notes", text("Notes on C")))))
            awaitSynced(a, b, c)
            listOf(a, b, c).forEach { device ->
                assertEquals("One on B", device.nameOf(one.cipherId), "$device")
                assertEquals("Two on A", device.nameOf(two.cipherId), "$device")
                assertEquals("Three", device.nameOf(three.cipherId), "$device")
            }
            // Each keeps a room with each of the other two, and one socket.
            vaults.forEach { vault ->
                val others = listOf(a, b, c).filter { it !== vault.device }.map { it.device }.toSet()
                assertEquals(others, assertNotNull(vault.link()).peers, "$vault")
                assertEquals(1, vault.wireOf().open.get(), "$vault")
            }
        } finally {
            vaults.forEach { it.close() }
        }
    }

    @Test
    fun `a device enrolled while the others run gets its rooms and syncs`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val va = LinkedVault(a, relay)
        val vb = LinkedVault(b, relay)
        var vc: LinkedVault? = null
        try {
            va.hold()
            vb.hold()
            val before = noteRow("Before")
            a.saved(NativeChange.NewItem(before))
            awaitSynced(a, b)

            // A shows the code; the room for C is A's at once, B's once B hears of it.
            val c = pairDevice(a, "C")
            eventually { assertNotNull(va.link()).peers == setOf(b.device, c.device) }
            vc = LinkedVault(c, relay).also { it.hold() }
            eventually { assertNotNull(vb.link()).peers == setOf(a.device, c.device) }
            val fromC = noteRow("From C")
            c.saved(NativeChange.NewItem(fromC))
            awaitSynced(a, b, c)
            assertEquals("Before", c.nameOf(before.cipherId))
            assertEquals("From C", b.nameOf(fromC.cipherId))
        } finally {
            listOfNotNull(va, vb, vc).forEach { it.close() }
        }
    }

    @Test
    fun `a removed device loses its room in the removal's transaction and is not dialled again`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val vaults = listOf(a, b, c).map { LinkedVault(it, relay) }
        val (va, vb) = vaults
        try {
            vaults.forEach { it.hold() }
            a.saved(NativeChange.NewItem(noteRow("First")))
            awaitSynced(a, b, c)
            val link = assertNotNull(va.link())
            eventually { link.rooms.value.keys == setOf(b.device, c.device) }

            // What A's link keeps, as the transaction that takes the removal sees it.
            var inTransaction: Set<Id>? = null
            val stopWatching = a.sessions.addKeptListener { _, _, _ ->
                inTransaction = link.peers
                null
            }
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(c.device))
            stopWatching()
            assertEquals(setOf(b.device), inTransaction)
            assertFalse(c.device in link.rooms.value)
            assertFalse(a.sessions.isOpen(a.accountId, c.device))

            // The others go on, and B drops C once it hears of the removal.
            val after = noteRow("After")
            b.saved(NativeChange.NewItem(after))
            eventually { a.nameOf(after.cipherId) == "After" }
            eventually { assertNotNull(vb.link()).peers == setOf(a.device) }

            // C keeps trying; nobody meets it again.
            eventually { c.sessions.running(c.accountId).isEmpty() }
            // Long enough for C to try again at least once.
            delay(FAST_LINK_TIMINGS.initiatorMaxRetryMs.milliseconds + 200.milliseconds)
            assertEquals(setOf(b.device), link.peers)
            assertFalse(a.sessions.isOpen(a.accountId, c.device))
            assertFalse(b.sessions.isOpen(b.accountId, c.device))
            assertTrue(c.sessions.running(c.accountId).isEmpty())
            assertSame(link, va.link())
        } finally {
            vaults.forEach { it.close() }
        }
    }

    @Test
    fun `after a dropped socket and a relay out of reach for a while, the link comes back and syncs`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val va = LinkedVault(a, relay)
        val vb = LinkedVault(b, relay)
        try {
            va.hold()
            vb.hold()
            a.saved(NativeChange.NewItem(noteRow("One")))
            awaitSynced(a, b)

            // The relay drops B's socket: B dials again, under a new peer id.
            val dials = vb.wireOf().dials.get()
            vb.wireOf().members.values.flatten().forEach { it.drop() }
            eventually { vb.wireOf().dials.get() > dials && vb.wireOf().open.get() == 1 }
            val two = noteRow("Two")
            a.saved(NativeChange.NewItem(two))
            eventually { b.nameOf(two.cipherId) == "Two" }

            // The relay goes out of reach, and both sockets with it.
            relay.reachable = false
            (va.wireOf().members.values + vb.wireOf().members.values).flatten().forEach { it.drop() }
            eventually { va.wireOf().open.get() == 0 && vb.wireOf().open.get() == 0 }
            val three = noteRow("Three")
            a.saved(NativeChange.NewItem(three))
            delay(500.milliseconds)
            assertNull(b.nameOf(three.cipherId))

            relay.reachable = true
            eventually { b.nameOf(three.cipherId) == "Three" }
            awaitSynced(a, b)
        } finally {
            va.close()
            vb.close()
        }
    }

    @Test
    fun `as the vault locks every socket closes and nothing runs, and unlocked again it syncs`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val va = LinkedVault(a, relay)
        val vb = LinkedVault(b, relay)
        try {
            va.hold()
            vb.hold()
            a.saved(NativeChange.NewItem(noteRow("One")))
            awaitSynced(a, b)

            va.lock()
            eventually { va.wireOf().open.get() == 0 && a.sessions.running(a.accountId).isEmpty() }
            val dials = va.wireOf().dials.get()
            val locked = noteRow("While locked")
            b.saved(NativeChange.NewItem(locked))
            delay(500.milliseconds)
            assertNull(a.nameOf(locked.cipherId))
            assertEquals(dials, va.wireOf().dials.get())
            assertEquals(0, va.wireOf().open.get())

            va.unlock()
            va.hold()
            eventually { a.nameOf(locked.cipherId) == "While locked" }
            awaitSynced(a, b)
        } finally {
            va.close()
            vb.close()
        }
    }

    @Test
    fun `two accounts on one device are two connections, under other peer ids, with no room in common`() = realTime {
        val relay = TestRelay()
        val p1 = firstDevice("P1")
        val q1 = secondAccount(p1, "Q1")
        val ofP = noteRow("Of P")
        p1.saved(NativeChange.NewItem(ofP))
        val ofQ = noteRow("Of Q")
        q1.saved(NativeChange.NewItem(ofQ))
        val p2 = pairDevice(p1, "P2")
        val q2 = pairDevice(q1, "Q2")
        // One vault holds both accounts: its lock and sessions serve both links.
        val x = LinkedVault(p1, relay)
        val vp2 = LinkedVault(p2, relay)
        val vq2 = LinkedVault(q2, relay)
        try {
            x.hold(p1.accountId)
            x.hold(q1.accountId)
            vp2.hold()
            vq2.hold()
            eventually { p2.nameOf(ofP.cipherId) == "Of P" && q2.nameOf(ofQ.cipherId) == "Of Q" }
            assertNull(p2.nameOf(ofQ.cipherId))
            assertNull(q2.nameOf(ofP.cipherId))

            val p = x.wireOf(p1.accountId)
            val q = x.wireOf(q1.accountId)
            assertEquals(1, p.open.get())
            assertEquals(1, q.open.get())
            assertTrue(p.rooms.keys.isNotEmpty() && q.rooms.keys.isNotEmpty())
            assertTrue((p.rooms.keys intersect q.rooms.keys).isEmpty(), "One peer id in both accounts.")
            val pRooms = p.rooms.values.flatten().toSet()
            val qRooms = q.rooms.values.flatten().toSet()
            assertTrue((pRooms intersect qRooms).isEmpty(), "One room name in both accounts.")
        } finally {
            listOf(x, vp2, vq2).forEach { it.close() }
        }
    }

    @Test
    fun `a sync with storage off still waits for live delivery without mailbox requests`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        listOf(a, b).forEach { assertTrue(NativeRelayStorage(it.manager).set(it.accountId, false)) }
        val item = noteRow("Live only")
        a.saved(NativeChange.NewItem(item))
        LinkedVault(a, mail.relay).use { va ->
            va.hold()
            eventually { va.wireOf().rooms.isNotEmpty() }
            LinkedVault(b, mail.relay).use { vb ->
                val result = vb.links.exchangeResult(b.accountId)
                assertTrue(result.done)
                assertNull(result.mailbox)
                assertEquals("Live only", b.nameOf(item.cipherId))
                assertNull(vb.link())
            }
        }
        assertTrue(mail.mailbox.queueRequests.isEmpty())
    }

    @Test
    fun `a sync of one account meets the peer there, returns within its bound when away, at once offline`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val va = LinkedVault(a, relay)
        val vb = LinkedVault(b, relay)
        try {
            val holdB = vb.hold()
            val fromB = noteRow("From B")
            b.saved(NativeChange.NewItem(fromB))
            val fromA = noteRow("From A")
            a.saved(NativeChange.NewItem(fromA))

            // The sync of the app: what it did before, then the exchange; it returns once
            // what came is committed, and lets go of the link.
            val sync = SyncByNativeAccountTokenImpl(
                db = a.manager,
                crypto = testNativeCrypto,
                clock = a.clock,
                blobs = testNativeBlobStore(a.manager),
                links = va.links,
            )
            sync(a.token).bind()
            assertEquals("From B", a.nameOf(fromB.cipherId))
            assertNull(va.link())
            eventually { va.wireOf().open.get() == 0 }
            eventually { b.nameOf(fromA.cipherId) == "From A" }
            awaitSynced(a, b)

            // While the foreground holds the link, a sync uses it.
            va.hold()
            eventually { va.link() != null && va.wireOf().open.get() == 1 }
            val held = va.link()
            val dials = va.wireOf().dials.get()
            b.saved(NativeChange.NewItem(noteRow("Later")))
            assertTrue(va.links.exchange(a.accountId))
            assertSame(held, va.link())
            assertEquals(dials, va.wireOf().dials.get())
            va.lock()
            va.unlock()

            // The peer away: the sync returns within the grace for a peer to show up.
            holdB.cancel()
            eventually { vb.wireOf().open.get() == 0 }
            val away = TimeSource.Monotonic.markNow()
            assertFalse(va.links.exchange(a.accountId))
            assertTrue(away.elapsedNow() < FAST_LINK_TIMINGS.presenceGraceMs.milliseconds + 5.seconds)

            // No network: at once, and no socket.
            va.connectivity.online.value = false
            val offlineDials = va.wireOf().dials.get()
            val offline = TimeSource.Monotonic.markNow()
            assertFalse(va.links.exchange(a.accountId))
            assertTrue(offline.elapsedNow() < 1.seconds)
            assertEquals(offlineDials, va.wireOf().dials.get())
        } finally {
            va.close()
            vb.close()
        }
    }

    @Test
    fun `linked devices beside a native account on one relay both sync, and share no socket`() = realTime {
        val relay = TestRelay()
        KeyguardSessionTestGroup(size = 2, relay = relay).use { group ->
            val (l1, l2) = group.devices
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val va = LinkedVault(a, relay)
            val vb = LinkedVault(b, relay)
            try {
                l1.startLive()
                l2.startLive()
                va.hold()
                vb.hold()
                l1.addForwarder("Forwarder")
                val item = noteRow("Item")
                a.saved(NativeChange.NewItem(item))
                eventually { "Forwarder" in l2.forwarders() }
                eventually { b.nameOf(item.cipherId) == "Item" }

                val linked = relay.clients.mapNotNull { it.idOrNull }.toSet()
                val native = va.wireOf().rooms.keys + vb.wireOf().rooms.keys
                assertTrue(linked.isNotEmpty() && native.isNotEmpty())
                assertTrue((linked intersect native).isEmpty(), "A socket of linked devices carries a native room.")
            } finally {
                va.close()
                vb.close()
            }
        }
    }

    @Test
    fun `a peer of a build that speaks no version of this one's is counted so, and no more once a Hello agreed`() =
        realTime {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            // A build of B that reads only a later format: nothing passes either way.
            b.formats = listOf(2uL)
            b.restart()
            val relay = TestRelay()
            val va = LinkedVault(a, relay)
            val vb = LinkedVault(b, relay)
            try {
                va.hold()
                vb.hold()
                var running: NativeAccountLink? = null
                eventually { va.link().also { running = it } != null }
                val link = assertNotNull(running)
                eventually { b.device in link.noTransportPeers }
                // A build of B that reads format 1: the session that agreed takes B out while it runs.
                vb.lock()
                b.formats = listOf(1uL)
                vb.unlock()
                vb.hold()
                eventually { a.sessions.isOpen(a.accountId, b.device) && b.device !in link.noTransportPeers }
            } finally {
                va.close()
                vb.close()
            }
        }

    @Test
    fun `a sync with a peer of no transport in common beside one it speaks with settles, and leaves it items`() =
        realTime {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val c = pairDevice(a, "C")
            settle(listOf(a, b, c))
            // A later build of C speaks no transport version of A's.
            c.transports = listOf(2uL)
            c.restart()
            val mail = TestMail()
            val vb = LinkedVault(b, mail.relay)
            val vc = LinkedVault(c, mail.relay)
            try {
                vb.hold()
                vc.hold()
                val item = noteRow("For both")
                a.saved(NativeChange.NewItem(item))
                // The exchange waits for B alone, and then leaves C what it owes it.
                val exchanged = LinkedVault(a, mail.relay).use { va -> va.links.exchange(a.accountId) }
                assertTrue(exchanged, "The exchange did not settle.")
                assertEquals("For both", b.nameOf(item.cipherId))
                assertTrue(mail.slot(a, c).isNotEmpty(), "Nothing was left for C.")
            } finally {
                vb.close()
                vc.close()
            }
        }

    @Test
    fun `a sync whose last frames wait behind the pace of the relay still hands the peer all of them`() = realTime {
        // A slow pace: as the sync settles, the tail of its session still waits in the outbox.
        val relay = TestRelay(limits = TestRelay.PRODUCTION_LIMITS.copy(messagesPerSecond = SLOW_MESSAGES_PER_SECOND))
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val vb = LinkedVault(b, relay)
        try {
            vb.hold()
            val item = noteRow("Behind the pace")
            a.saved(NativeChange.NewItem(item))
            val exchanged = LinkedVault(a, relay).use { va -> va.links.exchange(a.accountId) }
            assertTrue(exchanged, "The exchange did not settle.")
            eventually { b.nameOf(item.cipherId) == "Behind the pace" }
        } finally {
            vb.close()
        }
    }

    @Test
    fun `a released link writes what its rooms queued before its sockets close, unless the vault locks`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val va = LinkedVault(a, relay)
        val vb = LinkedVault(b, relay)
        try {
            val held = va.hold()
            vb.hold()
            a.saved(NativeChange.NewItem(noteRow("One")))
            awaitSynced(a, b)

            // The relay stops reading A: what A writes next stays in its outbox.
            val stalled = CompletableDeferred<Unit>()
            va.wireOf().beforeForward = {
                stalled.complete(Unit)
                awaitCancellation()
            }
            a.saved(NativeChange.NewItem(noteRow("Two")))
            withTimeout(10.seconds) { stalled.await() }
            held.cancel()
            // The cut below must find a socket that drains.
            eventually { va.connectorOf().isDraining() }
            assertEquals(1, va.wireOf().open.get(), "The socket closed with frames queued.")

            // The lock does not wait for them.
            val lockedAt = TimeSource.Monotonic.markNow()
            va.lock()
            eventually { va.wireOf().open.get() == 0 }
            val closedIn = lockedAt.elapsedNow()
            assertTrue(closedIn < LOCK_CUT, "The sockets closed $closedIn after the lock.")
        } finally {
            va.close()
            vb.close()
        }
    }

    @Test
    fun `deleting the account of a released link cuts the sockets that write its tail, and nothing more goes`() =
        realTime {
            val relay = TestRelay()
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val va = LinkedVault(a, relay)
            val vb = LinkedVault(b, relay)
            try {
                val held = va.hold()
                vb.hold()
                a.saved(NativeChange.NewItem(noteRow("One")))
                awaitSynced(a, b)

                // The relay stops reading A until the gate opens: what A writes next stays in its outbox.
                val stalled = CompletableDeferred<Unit>()
                val gate = CompletableDeferred<Unit>()
                val sentPastGate = AtomicInteger()
                va.wireOf().beforeForward = {
                    stalled.complete(Unit)
                    gate.await()
                    sentPastGate.incrementAndGet()
                    true
                }
                a.saved(NativeChange.NewItem(noteRow("Two")))
                withTimeout(10.seconds) { stalled.await() }
                held.cancel()
                // The deletion below must find a link that waits for its socket to drain.
                eventually { va.connectorOf().isDraining() }
                assertEquals(1, va.wireOf().open.get(), "The socket closed with frames queued.")

                val removedAt = TimeSource.Monotonic.markNow()
                withTimeout(LOCK_CUT) { a.locked { a.sessions.accountRemoved(a.accountId) }.joinAll() }
                gate.complete(Unit)
                eventually { va.wireOf().open.get() == 0 }
                val closedIn = removedAt.elapsedNow()
                assertEquals(0, sentPastGate.get(), "A frame went out after the account was deleted.")
                assertTrue(closedIn < LOCK_CUT, "The sockets closed $closedIn after the deletion.")
            } finally {
                va.close()
                vb.close()
            }
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class) // Job.parent: the vault's own job, the root of what a link gets.
    fun `a link whose connection fails to open, try after try, leaves no job of its own in the vault`() = realTime {
        val a = firstDevice("A")
        // The jobs the vault's own job holds as each try opens.
        val held = Collections.synchronizedList(mutableListOf<Int>())
        val va = LinkedVault(a, TestRelay(), beforeOpen = { unlocked ->
            val vault = generateSequence(unlocked) { it.parent }.last()
            held += vault.children.count()
            throw IllegalStateException("The network is out of reach.")
        })
        va.use {
            va.hold()
            eventually { held.size >= OPEN_TRIES }
            assertEquals(held.first(), held[OPEN_TRIES - 1], "Each failed open left a job in the vault: $held")
        }
    }

    @Test
    fun `as the vault locks, a socket that writes a paced tail closes at once, though the link still cleans up`() =
        realTime {
            val mail = TestMail()
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val holding = HoldingQueue(mail.mailbox)
            val timings = FAST_LINK_TIMINGS.copy(mailboxPollMs = 300L)
            val va = LinkedVault(a, mail.relay, timings = timings, queues = KeyguardRelayQueues { holding })
            val vb = LinkedVault(b, mail.relay)
            try {
                va.hold()
                vb.hold()
                a.saved(NativeChange.NewItem(noteRow("One")))
                awaitSynced(a, b)

                // A round of fetching waits on the relay; cancelled, it cleans up for a while.
                holding.armed = true
                withTimeout(10.seconds) { holding.listing.await() }
                // The relay stops reading A: what A writes next stays in its outbox.
                val stalled = CompletableDeferred<Unit>()
                va.wireOf().beforeForward = {
                    stalled.complete(Unit)
                    awaitCancellation()
                }
                a.saved(NativeChange.NewItem(noteRow("Two")))
                withTimeout(10.seconds) { stalled.await() }

                val lockedAt = TimeSource.Monotonic.markNow()
                va.lock()
                eventually { va.wireOf().open.get() == 0 }
                val closedIn = lockedAt.elapsedNow()
                assertTrue(closedIn < LOCK_CUT, "The sockets closed $closedIn after the lock.")
            } finally {
                va.close()
                vb.close()
            }
        }

    @Test
    fun `a link held again right after a release whose socket stalls opens within the close bound of the links`() =
        realTime {
            val relay = TestRelay()
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val va = LinkedVault(a, relay, closeDelayMs = WIRE_CLOSE_MS)
            val vb = LinkedVault(b, relay)
            try {
                val held = va.hold()
                vb.hold()
                a.saved(NativeChange.NewItem(noteRow("One")))
                awaitSynced(a, b)

                // The relay stops reading A, and the socket takes its time to close.
                val stalled = CompletableDeferred<Unit>()
                va.wireOf().beforeForward = {
                    stalled.complete(Unit)
                    awaitCancellation()
                }
                a.saved(NativeChange.NewItem(noteRow("Two")))
                withTimeout(10.seconds) { stalled.await() }

                val releasedAt = TimeSource.Monotonic.markNow()
                held.cancelAndJoin()
                va.hold()
                eventually { va.opened[a.accountId] == 2 }
                val waited = releasedAt.elapsedNow()
                assertTrue(waited < NEXT_LINK_BOUND, "The next link opened $waited after the release.")
            } finally {
                va.close()
                vb.close()
            }
        }

    /** TEST ONLY: queue slots of [inner] whose listing, once [armed], waits until cancelled, then cleans up. */
    private class HoldingQueue(private val inner: RelayMailboxQueue) : RelayMailboxQueue by inner {
        @Volatile
        var armed = false

        /** Completes as a listing waits. */
        val listing = CompletableDeferred<Unit>()

        private suspend fun hold() {
            if (!armed) return
            listing.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(HOLD_MS) }
            }
        }

        override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
            hold()
            return inner.list(ref)
        }

        override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
            hold()
            return inner.listMany(refs)
        }
    }

    private companion object {
        /** A pace of 16 messages a second, after a burst of 8. */
        const val SLOW_MESSAGES_PER_SECOND = 20

        /** Well under the drain bound of the relay connection. */
        val LOCK_CUT = 1.seconds

        /** A cleanup that outlasts [LOCK_CUT]. */
        const val HOLD_MS = 2_000L

        /** How long a socket of the links takes to close: the bound of a real one's close frame. */
        const val WIRE_CLOSE_MS = RelayHub.CLOSE_TIMEOUT_MS

        /** The links' own bound on the end of a link, `NativeLinks.CLOSE_TIMEOUT_MS`. */
        val NEXT_LINK_BOUND = 3.seconds

        /** Tries of a link to open its connection, a second and then two apart. */
        const val OPEN_TRIES = 3
    }
}

/** TEST ONLY: a second account on the database of [of], as on one device; its lock is its own object. */
private fun secondAccount(
    of: SyncDevice,
    name: String,
): SyncDevice {
    val account = newTestNativeAccount(driver = of.driver, schema = false)
    return SyncDevice(
        name = name,
        driver = account.driver,
        database = account.database,
        token = account.token,
        personSeed = account.draft.secrets.personSigningSeed.copyOf(),
        sealingSecret = account.draft.secrets.sealingSecret.copyOf(),
    )
}
