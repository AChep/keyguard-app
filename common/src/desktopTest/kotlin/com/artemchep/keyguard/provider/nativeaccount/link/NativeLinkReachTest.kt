package com.artemchep.keyguard.provider.nativeaccount.link

import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.RelayHoldState
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * When a link counts as out of the relay's reach: once it wanted the relay and did not reach it
 * for the whole of [NativeLinkTimings.outOfReachMs], however often it dialled meanwhile, and until
 * it reaches it or ends; and that a sync wakes a relay connection that waits to dial again. The
 * test ends each wait by hand, see [ReachClock].
 */
@Suppress("TooManyFunctions") // One test for each way in and out.
class NativeLinkReachTest {
    private val clock = ReachClock()

    @Test
    fun `each reason shows only once the time is up, with relay storage on and off`() = realTime {
        val mail = TestMail()
        val a = pair().first()
        val reasons = mapOf(
            RelayError.Network to SyncFailureCause.RELAY_NETWORK,
            RelayError.Unauthorized to SyncFailureCause.RELAY_REFUSED,
            RelayError.RateLimited to SyncFailureCause.RELAY_BUSY,
            RelayError.Incompatible to SyncFailureCause.RELAY_INCOMPATIBLE,
            RelayError.Http(status = 503) to SyncFailureCause.RELAY_OTHER,
        )
        for (storage in listOf(true, false)) {
            NativeRelayStorage(a.manager).set(a.accountId, storage)
            for ((error, cause) in reasons) {
                mail.relay.unreachable(error)
                LinkedVault(a, mail.relay, timings = clock.timings).use { va ->
                    val waits = clock.started.get()
                    va.hold()
                    eventually { clock.started.get() == waits + 1 }
                    eventually { va.dialled(error, storage) }
                    assertNull(va.failure(), "$error shows at once.")
                    clock.pass()
                    va.awaitFailure(cause)

                    mail.relay.reachable = true
                    va.awaitFailure(null)
                    eventually { clock.waiting.get() == 0 }
                }
            }
        }
    }

    @Test
    fun `a redial and another error start no new wait, and the last error shows`() = realTime {
        val a = pair().first()
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        LinkedVault(a, relay, timings = clock.timings).use { va ->
            val dials = va.countDials()
            val seen = Collections.synchronizedList(mutableListOf<SyncFailureCause?>())
            val collector = launch { va.failures.relayFailure(a.accountId).collect { seen += it } }
            va.hold()
            eventually { dials.get() >= 2 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            relay.refusal = RelayError.Unauthorized
            va.awaitFailure(SyncFailureCause.RELAY_REFUSED)
            assertEquals(1, clock.started.get())
            // Never gone between the two.
            assertEquals(listOf(null, SyncFailureCause.RELAY_NETWORK, SyncFailureCause.RELAY_REFUSED), seen.toList())
            collector.cancelAndJoin()
        }
    }

    @Test
    fun `a plan that changes starts no new wait`() = realTime {
        val a = pair().first()
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        LinkedVault(a, relay, timings = clock.timings).use { va ->
            va.hold()
            val link = va.awaitLink()
            eventually { clock.started.get() == 1 && link.relay.value != null }
            // The mailbox goes, and comes back.
            val storage = NativeRelayStorage(a.manager)
            storage.set(a.accountId, false)
            eventually { link.relay.value == null }
            storage.set(a.accountId, true)
            eventually { link.relay.value != null }
            // Another room.
            val c = pairDevice(a, "C")
            eventually { c.device in link.peers }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            storage.set(a.accountId, false)
            eventually { link.relay.value == null }
            delay(QUIET_MS)
            assertEquals(SyncFailureCause.RELAY_NETWORK, va.failure())
            assertEquals(1, clock.started.get())
        }
    }

    @Test
    fun `a link that ends with an exception each time it runs waits once, and is a failed sync`() = realTime {
        val a = pair().first()
        val relay = TestRelay()
        val broken = AtomicBoolean(true)
        val vault = LinkedVault(a, relay, timings = clock.timings, beforeOpen = { check(!broken.get()) })
        vault.use { va ->
            va.hold()
            eventually { (va.opened[a.accountId] ?: 0) >= 2 }
            assertNull(va.failure())
            clock.pass()
            va.awaitFailure(SyncFailureCause.SYNC)
            assertEquals(1, clock.started.get())

            broken.set(false)
            va.awaitFailure(null)
            // The exception is over: what fails later is the relay.
            relay.unreachable(RelayError.Network)
            va.wireOf().dropAll()
            eventually { clock.started.get() == 2 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
        }
    }

    @Test
    fun `a run that ends with an exception and the one after it are one outage`() = realTime {
        val a = pair().first()
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        // The end of a run takes a while: meanwhile the link has neither a room nor a connection.
        val vault = LinkedVault(a, relay, timings = clock.timings, beforeClose = { Thread.sleep(QUIET_MS) })
        vault.use { va ->
            val seen = Collections.synchronizedList(mutableListOf<SyncFailureCause?>())
            val collector = launch { va.failures.relayFailure(a.accountId).collect { seen += it } }
            va.hold()
            eventually { clock.started.get() == 1 }
            // The connections of the run fail for good.
            va.connectorOf().close()
            eventually { va.opened[a.accountId] == 2 && va.connectorOf().isClosed.not() }
            assertEquals(1, clock.started.get())
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            va.connectorOf().close()
            eventually { va.opened[a.accountId] == 3 }
            assertEquals(1, clock.started.get())
            assertEquals(listOf<SyncFailureCause?>(null), seen.filter { it == null })
            collector.cancelAndJoin()
        }
    }

    @Test
    fun `an account with no other device never waits for the relay, also after an exception`() = realTime {
        val a = firstDevice("A")
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        val opens = AtomicInteger()
        val vault = LinkedVault(a, relay, timings = clock.timings, beforeOpen = { check(opens.incrementAndGet() > 1) })
        vault.use { va ->
            va.hold()
            // Before its first plan, the link does not know that it is alone.
            eventually { clock.waiting.get() == 1 }
            eventually { opens.get() == 2 && clock.waiting.get() == 0 }
            delay(QUIET_MS)
            assertEquals(1, clock.started.get())
            assertNull(va.failure())
        }
    }

    @Test
    fun `an exception after a plan with no other device counts until the next plan`() = realTime {
        val a = firstDevice("A")
        val relay = TestRelay()
        val opens = AtomicInteger()
        val vault = LinkedVault(a, relay, timings = clock.timings, beforeOpen = { check(opens.incrementAndGet() > 1) })
        vault.use { va ->
            va.hold()
            val link = va.awaitLink()
            // The first run fails, and the second has a plan: the link is alone.
            eventually { opens.get() == 2 && clock.waiting.get() == 0 }
            // A device paired since would wait for a plan that no run gets to.
            link.broke()
            eventually { clock.waiting.get() == 1 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.SYNC)

            pairDevice(a, "B")
            va.awaitFailure(null)
        }
    }

    @Test
    fun `the failure goes with the last other device`() = realTime {
        val (a, b) = pair()
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        LinkedVault(a, relay, timings = clock.timings).use { va ->
            va.hold()
            eventually { clock.started.get() == 1 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(b.device))
            va.awaitFailure(null)
            assertNotNull(va.link())
            assertEquals(1, clock.started.get())
        }
    }

    @Test
    fun `a device known to be offline does not blame the relay, and waits the whole time again once online`() =
        realTime {
            val a = pair().first()
            val relay = TestRelay().apply { unreachable(RelayError.Network) }
            LinkedVault(a, relay, timings = clock.timings).use { va ->
                va.connectivity.online.value = false
                va.hold()
                eventually { clock.waiting.get() == 1 }
                clock.pass()
                eventually { clock.waiting.get() == 0 }
                delay(QUIET_MS)
                assertNull(va.failure())
                assertEquals(1, clock.started.get())

                va.connectivity.online.value = true
                eventually { clock.started.get() == 2 }
                assertNull(va.failure())
                clock.pass()
                va.awaitFailure(SyncFailureCause.RELAY_NETWORK)

                // Offline later, what shows stays until the link reaches the relay.
                va.connectivity.online.value = false
                delay(QUIET_MS)
                assertEquals(SyncFailureCause.RELAY_NETWORK, va.failure())
                relay.reachable = true
                va.connectivity.online.value = true
                va.awaitFailure(null)
            }
        }

    @Test
    fun `a check of the network that throws counts as online`() = realTime {
        val a = pair().first()
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        LinkedVault(a, relay, timings = clock.timings).use { va ->
            va.connectivity.broken = true
            va.hold()
            eventually { clock.waiting.get() == 1 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            relay.reachable = true
            va.awaitFailure(null)
        }
    }

    @Test
    fun `the wait and the failure end with the link, and as the vault locks`() = realTime {
        val a = pair().first()
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        LinkedVault(a, relay, timings = clock.timings).use { va ->
            // Let go, before the time is up and after.
            var hold = va.hold()
            eventually { clock.waiting.get() == 1 }
            hold.cancelAndJoin()
            eventually { clock.waiting.get() == 0 }
            assertNull(va.failure())
            hold = va.hold()
            eventually { clock.started.get() == 2 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            hold.cancelAndJoin()
            va.awaitFailure(null)

            // Locked, before the time is up and after.
            va.hold()
            eventually { clock.waiting.get() == 1 }
            va.lock()
            eventually { clock.waiting.get() == 0 }
            va.unlock()
            va.hold()
            eventually { clock.started.get() == 4 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            va.lock()
            va.awaitFailure(null)
        }
    }

    @Test
    fun `a link that starts while the one before it closes keeps its own failure`() = realTime {
        val a = pair().first()
        val relay = TestRelay().apply { unreachable(RelayError.Network) }
        val closing = CountDownLatch(1)
        val vault = LinkedVault(
            device = a,
            relay = relay,
            timings = clock.timings,
            beforeClose = { closing.await(CLOSE_SECONDS, TimeUnit.SECONDS) },
        )
        vault.use { va ->
            val first = va.hold()
            eventually { clock.started.get() == 1 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            first.cancelAndJoin()
            va.hold()
            // The old one is still closing: its failure went, and the new one has not begun.
            va.awaitFailure(null)
            delay(QUIET_MS)
            assertEquals(1, clock.started.get())

            closing.countDown()
            eventually { clock.started.get() == 2 }
            clock.pass()
            va.awaitFailure(SyncFailureCause.RELAY_NETWORK)
            delay(QUIET_MS)
            assertEquals(SyncFailureCause.RELAY_NETWORK, va.failure())
        }
    }

    @Test
    fun `a sync dials a relay that waits to connect again, once, and its round answers for the new connection`() =
        realTime {
            val mail = TestMail().apply { relay.unreachable(RelayError.RateLimited) }
            val a = pair().first()
            LinkedVault(a, mail.relay, timings = clock.timings).use { va ->
                val dials = va.countDials()
                va.hold()
                val link = va.awaitLink()
                // Three refused: the next wait takes at least 3.2 s.
                eventually { dials.get() == 3 && link.relay.value?.state is RelayHoldState.Disconnected }
                val refused = launch { va.links.exchangeResult(a.accountId) }
                // Sooner than the back-off alone would dial.
                withTimeout(3.seconds) { while (dials.get() < 4) delay(5) }
                // Refused again, the sync waits with the back-off: no more dials.
                delay(1.seconds)
                assertEquals(4, dials.get())
                refused.cancelAndJoin()

                mail.relay.reachable = true
                val woken = async { va.links.exchangeResult(a.accountId) }
                // The wait after the fourth takes at least 6.4 s.
                withTimeout(4.seconds) { while (va.wireOf().open.get() < 1) delay(5) }
                assertEquals(NativeFetchEnd.Done, woken.await().mailbox?.end)
                // On a connection that is open, a sync dials nothing.
                va.links.exchangeResult(a.accountId)
                assertEquals(5, dials.get())
            }
        }

    @Test
    fun `a round asked for right after a wake is answered by that dial, not by the failure before it`() = realTime {
        val mail = TestMail().apply { relay.unreachable(RelayError.Network) }
        val a = pair().first()
        LinkedVault(a, mail.relay, timings = clock.timings).use { va ->
            val dials = AtomicInteger()
            va.wireOf().beforeDial = {
                delay(DIAL_MS)
                dials.incrementAndGet()
            }
            va.hold()
            val link = va.awaitLink()
            repeat(WAKES) { wake ->
                eventually { link.relay.value?.state is RelayHoldState.Disconnected }
                val before = dials.get()
                link.wakeRelay()
                assertEquals(NativeFetchEnd.Failed, link.awaitRound()?.end)
                assertTrue(dials.get() > before, "The answer to wake $wake came before its dial.")
            }
        }
    }

    // ---------------------------------------------------------------- the helpers

    /** Two devices that know each other. */
    private suspend fun pair(): List<SyncDevice> {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        return listOf(a, b)
    }

    private fun TestRelay.unreachable(error: RelayError) {
        refusal = error
        reachable = false
    }

    private fun LinkedVault.countDials(): AtomicInteger {
        val dials = AtomicInteger()
        wireOf().beforeDial = { dials.incrementAndGet() }
        return dials
    }

    private suspend fun LinkedVault.awaitLink(): NativeAccountLink {
        eventually { link() != null }
        return assertNotNull(link())
    }

    /** The link keeps the [error] of a dial: of the connection it holds, or of a room where relay storage is off. */
    private suspend fun LinkedVault.dialled(
        error: RelayError,
        storage: Boolean,
    ): Boolean {
        val link = awaitLink()
        val relay = link.relay.value
        if (storage) return relay?.error == error
        return relay == null && link.rooms.value.values.any { it.error == error }
    }

    private suspend fun LinkedVault.failure() = failures.relayFailure(device.accountId).first()

    private suspend fun LinkedVault.awaitFailure(cause: SyncFailureCause?) = eventually { failure() == cause }

    private companion object {
        /** Long enough for a wait or a failure that must not come. */
        const val QUIET_MS = 200L

        /** How long a dial takes at least: longer than a stale answer to a round. */
        const val DIAL_MS = 20L

        /** Enough for the two to race. */
        const val WAKES = 40

        /** The longest a link of these tests takes to close. */
        const val CLOSE_SECONDS = 30L
    }
}

/** TEST ONLY: ends the links' waits for the relay by hand; every other pause is real. */
private class ReachClock {
    /** The waits begun so far. */
    val started = AtomicInteger()

    /** The waits under way. */
    val waiting = AtomicInteger()

    private val passed = MutableStateFlow(0)

    val timings = FAST_LINK_TIMINGS.copy(
        pause = { ms -> if (ms == FAST_LINK_TIMINGS.outOfReachMs) await() else delay(ms) },
    )

    /** Ends every wait begun so far. */
    fun pass() {
        passed.value = started.get()
    }

    private suspend fun await() {
        val turn = started.incrementAndGet()
        waiting.incrementAndGet()
        try {
            passed.first { it >= turn }
        } finally {
            waiting.decrementAndGet()
        }
    }
}
