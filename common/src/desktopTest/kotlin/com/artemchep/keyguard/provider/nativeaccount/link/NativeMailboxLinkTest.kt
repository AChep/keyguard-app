package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudget
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudgets
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueuePriority
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.ScriptedQueue
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * When a link fetches what other devices left in the mailbox: once
 * its connection to the relay has a ticket, then by its poll and after a reconnect, and for a
 * sync of one account; never on a relay that keeps no queue slots, and with no connection of
 * its own for an account that has no other device.
 */
class NativeMailboxLinkTest {
    @Test
    fun `a sync of one account waits for the first round, and then ends`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("Left while away")
        a.saved(NativeChange.NewItem(item))
        mail.put(a, b, leftItems(a, b))
        // A is not online: the round alone brings the item.
        LinkedVault(b, mail.relay).use { vb ->
            assertTrue(vb.links.exchange(b.accountId))
            assertEquals("Left while away", b.nameOf(item.cipherId))
            assertTrue(mail.slot(a, b).isEmpty())
            assertNull(vb.link())
            eventually { vb.wireOf().open.get() == 0 }
        }
    }

    @Test
    fun `a device that keeps no room fetches in a sync, and an account with no other device opens nothing`() =
        realTime {
            val mail = TestMail()
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            settle(listOf(a, b))
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
            val removal = leftItems(a, b, shown = Ends.None)
            mail.put(a, b, removal)
            LinkedVault(b, mail.relay).use { vb ->
                // B takes its removal, and keeps no room from then on.
                assertTrue(vb.links.exchange(b.accountId))
                assertTrue(mail.slot(a, b).isEmpty())
                val opened = vb.opened.getValue(b.accountId)

                // Left again, as when the delete was lost: fetched by a sync, with no room.
                mail.put(a, b, removal)
                val gets = mail.requests("GET")
                assertFalse(vb.links.exchange(b.accountId))
                assertEquals(gets + 1, mail.requests("GET"))
                assertTrue(mail.slot(a, b).isEmpty())
                assertEquals(opened + 1, vb.opened.getValue(b.accountId))
            }

            // An account with no other device: no link is opened for a sync, and a held one
            // opens no connection.
            val driver = CountingDriver(openDriver())
            val alone = firstDevice("Alone", driver = driver)
            LinkedVault(alone, mail.relay).use { vault ->
                val before = driver.statementLoads.get()
                assertFalse(vault.links.exchange(alone.accountId))
                assertEquals(before, driver.statementLoads.get())
                assertNull(vault.opened[alone.accountId])
                vault.hold()
                eventually { vault.link() != null }
                assertNull(assertNotNull(vault.link()).awaitFirstRound())
                assertEquals(0, vault.wireOf().dials.get())
            }
        }

    @Test
    fun `a held link runs a round once its connection has a ticket, then by its poll`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val timings = FAST_LINK_TIMINGS.copy(mailboxPollMs = 300L)
        LinkedVault(b, mail.relay, timings = timings).use { vb ->
            vb.hold()
            eventually { vb.link() != null }
            val link = assertNotNull(vb.link())
            assertEquals(NativeFetchRound(), link.awaitFirstRound())

            val item = noteRow("By the poll")
            a.saved(NativeChange.NewItem(item))
            mail.put(a, b, leftItems(a, b))
            eventually { b.nameOf(item.cipherId) == "By the poll" }
            eventually { link.rounds.value >= 2 }
            eventually { mail.slot(a, b).isEmpty() }
            assertEquals(1, vb.wireOf().dials.get())
        }
    }

    @Test
    fun `a reconnect runs a round on the new connection`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // No round by the poll while the test runs.
        val timings = FAST_LINK_TIMINGS.copy(mailboxPollMs = 600_000L)
        LinkedVault(b, mail.relay, timings = timings).use { vb ->
            vb.hold()
            eventually { vb.link() != null }
            val link = assertNotNull(vb.link())
            assertNotNull(link.awaitFirstRound())
            assertEquals(1, link.rounds.value)

            val item = noteRow("After a reconnect")
            a.saved(NativeChange.NewItem(item))
            mail.put(a, b, leftItems(a, b))
            vb.wireOf().dropAll()
            eventually { b.nameOf(item.cipherId) == "After a reconnect" }
            eventually { link.rounds.value == 2 }
            assertTrue(vb.wireOf().dials.get() >= 2)
        }
    }

    @Test
    fun `a relay that keeps no queue slots gets no round, and a sync ends`() = realTime {
        val relay = TestRelay()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        LinkedVault(b, relay).use { vb ->
            assertFalse(vb.links.exchange(b.accountId))
            vb.hold()
            eventually { vb.link() != null }
            val link = assertNotNull(vb.link())
            assertNull(link.awaitFirstRound())
            assertEquals(0, link.rounds.value)
            assertNull(link.lastRound.value)
        }
    }

    @Test
    fun `with relay storage off a link fetches nothing, and nothing is left`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        // Rows waited for A: turning relay storage off drops them, in the same transaction.
        b.saved(NativeChange.NewItem(noteRow("Before")))
        assertTrue(b.outbox(a.device).isNotEmpty())
        assertTrue(runBlocking { NativeRelayStorage(b.manager).set(b.accountId, false) })
        val token = b.locked { database ->
            database.accountQueries.getByAccountId(b.accountId).executeAsOne().data_ as NativeAccountToken
        }
        assertFalse(token.relayStorage)
        assertTrue(b.outbox(a.device).isEmpty())
        // A change from now on writes no row.
        b.saved(NativeChange.NewItem(noteRow("After")))
        assertTrue(b.outbox(a.device).isEmpty())

        // What A left stays on the relay: B's link holds no connection for it and runs no round.
        mail.put(a, b, leftItems(a, b))
        val gets = mail.requests("GET")
        LinkedVault(b, mail.relay).use { vb ->
            assertFalse(vb.links.exchange(b.accountId))
            vb.hold()
            eventually { vb.link() != null }
            val link = assertNotNull(vb.link())
            assertNull(link.awaitFirstRound())
            assertEquals(0, link.rounds.value)
        }
        assertEquals(gets, mail.requests("GET"))
        assertTrue(mail.slot(a, b).isNotEmpty())
    }

    @Test
    fun `off before a ticket releases the waiting round and leave across two leases`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val dial = CompletableDeferred<Unit>()
        LinkedVault(b, mail.relay).use { vb ->
            vb.wireOf().beforeDial = { dial.await() }
            vb.hold()
            vb.hold()
            eventually { vb.link()?.relay?.value != null }
            val link = assertNotNull(vb.link())
            val queued = async(start = CoroutineStart.UNDISPATCHED) { link.awaitRound() }
            val leave = async(start = CoroutineStart.UNDISPATCHED) { link.leaveDue() }
            val storage = NativeRelayStorage(b.manager)
            assertTrue(storage.set(b.accountId, false))
            assertTrue(storage.set(b.accountId, true))
            withTimeout(3_000L) {
                assertNull(queued.await())
                assertTrue(leave.await())
            }
            dial.complete(Unit)
            assertNotNull(link.awaitFirstRound())
            assertEquals(1, link.rounds.value)
        }
    }

    @Test
    fun `off releases queued and running work under another lease and on starts fresh`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        b.saved(NativeChange.NewItem(noteRow("Waiting")))
        val storage = NativeRelayStorage(b.manager)
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val budget = RelayQueueBudget(
            nowMs = { if (resume.isCompleted) 120_000L else 0L },
            sleep = {
                waiting.complete(Unit)
                resume.await()
            },
        )
        budget.pause(60)
        LinkedVault(b, mail.relay, relayBudgets = RelayQueueBudgets { budget }).use { vb ->
            vb.hold()
            waiting.await()
            val link = assertNotNull(vb.link())
            val first = async(start = CoroutineStart.UNDISPATCHED) { link.awaitFirstRound() }
            val queued = async(start = CoroutineStart.UNDISPATCHED) { link.awaitRound() }
            val leave = async(start = CoroutineStart.UNDISPATCHED) { link.leaveDue() }
            assertTrue(storage.set(b.accountId, false))
            withTimeout(3_000L) {
                assertNull(first.await())
                assertNull(queued.await())
                assertTrue(leave.await())
                assertNull(link.awaitRound())
            }
            assertEquals(0, mail.requests("LIST"))
            assertNull(link.lastRound.value)
            assertTrue(storage.set(b.accountId, true))
            resume.complete(Unit)
            assertNotNull(withTimeout(3_000L) { link.awaitFirstRound() })
            assertTrue(link === vb.link())
        }
    }

    @Test
    fun `new mail survives a stalled delete while a stalled listing alone achieves nothing`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val item = noteRow("Committed")
        a.saved(NativeChange.NewItem(item))
        mail.put(a, b, leftItems(a, b))
        val budget = RelayQueueBudget()
        val queue = ScriptedQueue(mail.mailbox)
        queue.onOther = { method ->
            if (method == "GET") budget.pause(60)
            null
        }
        LinkedVault(
            b,
            mail.relay,
            timings = FAST_LINK_TIMINGS.copy(exchangeDeadlineMs = 2_000L),
            queues = KeyguardRelayQueues { queue },
            relayBudgets = RelayQueueBudgets { budget },
        ).use { vb ->
            val result = vb.links.exchangeResult(b.accountId)
            assertTrue(result.done)
            assertTrue(assertNotNull(result.mailbox).incomplete)
            assertEquals("Committed", b.nameOf(item.cipherId))
            assertTrue(mail.slot(a, b).isNotEmpty())
            assertFalse(vb.links.exchange(b.accountId))
        }
    }

    @Test
    fun `a settled exchange survives unavailable storage and a stalled budget`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val budget = RelayQueueBudget()
        val timings = FAST_LINK_TIMINGS.copy(exchangeDeadlineMs = 2_000L)
        LinkedVault(a, mail.relay).use { va ->
            va.hold()
            LinkedVault(
                b,
                mail.relay,
                timings = timings,
                queues = KeyguardRelayQueues.NONE,
                relayBudgets = RelayQueueBudgets { budget },
            ).use { vb ->
                vb.hold()
                eventually { b.sessions.isSettled(b.accountId, a.device) }
                val unavailable = vb.links.exchangeResult(b.accountId)
                assertTrue(unavailable.done)
                assertTrue(assertNotNull(unavailable.mailbox?.round).failed > 0)
                budget.pause(60)
                val stalled = vb.links.exchangeResult(b.accountId)
                assertTrue(stalled.done)
                assertTrue(assertNotNull(stalled.mailbox).incomplete)
            }
        }
    }

    /**
     * Another account on the same relay keeps the share of the relay's budget that work for
     * devices that are not active may spend used up. B's rounds read A's slot, active, as active
     * work, then the slot of R, removed, as background work, which waits for the budget. Each
     * round's background work gives way once the next poll is due: the round keeps where it
     * stands and ends, and the next reads A's slot on time.
     */
    @Test
    fun `another account's background work on the relay's budget holds back no poll`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val r = pairDevice(a, "R")
        settle(listOf(a, b, r))
        assertIs<NativeHostAnswer.Signed>(a.removeDevice(r.device))
        settle(listOf(a, b))
        val budget = RelayQueueBudget(units = 2 * BUSY_UNITS, reserve = BUSY_UNITS)
        // The other account's work for devices that are not active, which never lets up.
        val other = launch { while (true) budget.take(1, RelayQueuePriority.Background) }
        try {
            val timings = FAST_LINK_TIMINGS.copy(mailboxPollMs = POLL_MS)
            LinkedVault(b, mail.relay, timings = timings, relayBudgets = RelayQueueBudgets { budget }).use { vb ->
                vb.hold()
                eventually { vb.link() != null }
                val link = assertNotNull(vb.link())
                val started = TimeSource.Monotonic.markNow()
                eventually { link.rounds.value >= ROUNDS }
                val took = started.elapsedNow()
                assertTrue(took < (POLL_MS * (ROUNDS + 2)).milliseconds, "$ROUNDS rounds took $took.")
            }
        } finally {
            other.cancel()
        }
    }

    private companion object {
        /** How often the link of the test with a busy budget polls, in milliseconds. */
        const val POLL_MS = 500L

        /** The rounds that test waits for. */
        const val ROUNDS = 4

        /** The units of the busy budget that only active work may spend, and as many beside them. */
        const val BUSY_UNITS = 20
    }
}

class NativeRelayTokenLinkTest {
    @Test
    fun `changing the token or either server reconnects a held link and its mailbox`() = realTime {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val token = b.token.copy(relayUrl = "wss://relay.example.org", relayAccessToken = "first-token")
        b.locked { it.accountQueries.insert(accountId = b.accountId, data = token) }
        val seen = CopyOnWriteArrayList<RelayEndpoint>()
        val queues = KeyguardRelayQueues { endpoint ->
            seen += endpoint
            mail.relay.queues.get(endpoint)
        }
        LinkedVault(b, mail.relay, queues = queues).use { vault ->
            vault.hold()
            eventually { seen.size == 1 }
            val storage = NativeRelayStorage(b.manager)
            val network = token.relayNetwork()
            assertTrue(storage.set(b.accountId, network.copy(accessToken = " second-token ")))
            eventually { seen.size == 2 }
            assertTrue(storage.set(b.accountId, network.copy(accessToken = null)))
            eventually { seen.size == 3 }
            assertEquals(listOf("first-token", "second-token", null), seen.map { it.token })
            val changed = P2pNetwork(relayUrl = "wss://other.example.org")
            assertTrue(storage.set(b.accountId, changed))
            eventually { seen.size == 4 }
            assertEquals("wss://other.example.org/v1/ws", seen.last().webSocketUrl)
            assertNull(seen.last().token)
            val ice = "https://ice.example.org/servers"
            assertTrue(storage.set(b.accountId, changed.copy(iceUrl = ice)))
            eventually { seen.size == 5 }
            assertEquals(ice, seen.last().iceServersUrl)
            assertEquals(5, vault.opened[b.accountId])
        }
    }
}
