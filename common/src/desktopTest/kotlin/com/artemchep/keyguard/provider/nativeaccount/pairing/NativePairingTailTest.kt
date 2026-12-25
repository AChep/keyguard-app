package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.RelayCodec
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.keyguard.transport.isDraining
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import io.ktor.websocket.Frame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The tail of a pairing: the last frames of a side whose room ends
 * while the pace of the relay still holds them reach the other side, and a pairing cancelled
 * meanwhile, or whose account goes, closes its connection at once.
 */
@Suppress("TooManyFunctions") // One test per way a pairing's tail ends, and the helpers they share.
class NativePairingTailTest {
    @Test
    fun `a pairing whose last frames still wait as it ends hands the peer all of them`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val aNetwork = PairingNetwork(relay)
        // The stream closes the relay hands A.
        val closesToA = AtomicInteger()
        aNetwork.beforeDeliver = { frame -> if (streamType(frame) == TYPE_CLOSE) closesToA.incrementAndGet() }
        val b = ReadingVault("B", relay)
        // B's close leaves after the end of B's pairing.
        b.network.beforeForward = { payload ->
            if (payload.first().toInt() == TYPE_CLOSE) delay(SLOW_CLOSE_MS)
            true
        }
        val (shower, reader) = scope.pair(relay, a, aNetwork, b)

        assertIs<EnrollmentStep.Done>(reader.awaitEnd())
        assertIs<EnrollmentStep.Done>(shower.awaitEnd())
        assertEquals(1, closesToA.get(), "B's close did not reach A.")
    }

    @Test
    fun `a pairing cancelled while its last frames wait closes its connection at once`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val closed = CompletableDeferred<Unit>()
        val b = ReadingVault("B", relay, onClose = { closed.complete(Unit) })
        // The relay stops reading B at its close.
        val closeStalled = CompletableDeferred<Unit>()
        b.network.beforeForward = { payload ->
            if (payload.first().toInt() == TYPE_CLOSE) {
                closeStalled.complete(Unit)
                awaitCancellation()
            }
            true
        }
        val (_, reader) = scope.pair(relay, a, PairingNetwork(relay), b)

        withTimeout(PAIRING_TIMEOUT) { closeStalled.await() }
        // B's room ended: its connection drains.
        eventually { b.network.lastConnector().isDraining() }
        assertFalse(closed.isCompleted, "The connection closed before the cancel.")
        val cancelledAt = TimeSource.Monotonic.markNow()
        reader.cancel()
        withTimeout(PAIRING_TIMEOUT) { closed.await() }
        val closedIn = cancelledAt.elapsedNow()
        assertTrue(closedIn < CUT, "The connection closed $closedIn after the cancel.")
    }

    @Test
    fun `an account removed while a showing pairing's last frames wait ends the wait, and the pairing stays done`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val closed = CompletableDeferred<Unit>()
            val aNetwork = PairingNetwork(relay, onClose = { closed.complete(Unit) })
            // B ends first, so A's stream sends no close: the relay stops answering A's WebSocket close.
            val closeStalled = CompletableDeferred<Unit>()
            aNetwork.beforeClose = {
                closeStalled.complete(Unit)
                awaitCancellation()
            }
            val (shower, _) = scope.pair(relay, a, aNetwork, ReadingVault("B", relay))

            withTimeout(PAIRING_TIMEOUT) { closeStalled.await() }
            eventually { aNetwork.lastConnector().isDraining() }
            assertFalse(closed.isCompleted, "The connection closed before the removal.")
            val removedAt = TimeSource.Monotonic.markNow()
            withTimeout(CUT) { a.locked { a.sessions.accountRemoved(a.accountId) }.joinAll() }
            withTimeout(PAIRING_TIMEOUT) { closed.await() }
            val closedIn = removedAt.elapsedNow()
            assertTrue(closedIn < CUT, "The connection closed $closedIn after the removal.")
            assertIs<EnrollmentStep.Done>(shower.awaitEnd())
        }

    @Test
    fun `a removal of the account before a showing pairing's last frames wait leaves no wait`() =
        pairingTest { relay, scope ->
            val a = showingDevice()
            val closed = CompletableDeferred<Unit>()
            val aNetwork = PairingNetwork(relay, onClose = { closed.complete(Unit) })
            aNetwork.beforeClose = { awaitCancellation() }
            // B's close reaches A once the account is gone: A's room ends after the removal.
            val closeArrived = CompletableDeferred<Unit>()
            val removed = CompletableDeferred<Unit>()
            aNetwork.beforeDeliver = { frame ->
                if (streamType(frame) == TYPE_CLOSE) {
                    closeArrived.complete(Unit)
                    removed.await()
                }
            }
            val (shower, _) = scope.pair(relay, a, aNetwork, ReadingVault("B", relay))

            withTimeout(PAIRING_TIMEOUT) { closeArrived.await() }
            withTimeout(CUT) { a.locked { a.sessions.accountRemoved(a.accountId) }.joinAll() }
            val removedAt = TimeSource.Monotonic.markNow()
            removed.complete(Unit)
            withTimeout(PAIRING_TIMEOUT) { closed.await() }
            val closedIn = removedAt.elapsedNow()
            assertTrue(closedIn < CUT, "The connection closed $closedIn after the removal.")
            assertIs<EnrollmentStep.Done>(shower.awaitEnd())
        }

    @Test
    fun `a removal of the account a pairing installed, while its last frames wait, ends the wait`() =
        pairingTest { relay, scope ->
            val closed = CompletableDeferred<Unit>()
            val b = ReadingVault("B", relay, onClose = { closed.complete(Unit) })
            val closeStalled = CompletableDeferred<Unit>()
            b.network.stallCloses(closeStalled)
            val (_, reader) = scope.pair(relay, showingDevice(), PairingNetwork(relay), b)

            withTimeout(PAIRING_TIMEOUT) { closeStalled.await() }
            eventually { b.network.lastConnector().isDraining() }
            assertFalse(closed.isCompleted, "The connection closed before the removal.")
            val removedAt = TimeSource.Monotonic.markNow()
            withTimeout(CUT) { b.sessions.accountRemoved(b.tokens().single().id).joinAll() }
            withTimeout(PAIRING_TIMEOUT) { closed.await() }
            val closedIn = removedAt.elapsedNow()
            assertTrue(closedIn < CUT, "The connection closed $closedIn after the removal.")
            assertIs<EnrollmentStep.Done>(reader.awaitEnd())
        }

    @Test
    fun `a removal of the account a pairing installed, right after the install, leaves no wait`() =
        pairingTest { relay, scope ->
            val closed = CompletableDeferred<Unit>()
            val removedAt = CompletableDeferred<TimeSource.Monotonic.ValueTimeMark>()
            lateinit var b: ReadingVault
            b = ReadingVault(
                name = "B",
                relay = relay,
                onClose = { closed.complete(Unit) },
                // The first change that leaves an account here is the install.
                afterMutate = {
                    val token = b.tokens().singleOrNull()
                    if (token != null && !removedAt.isCompleted) {
                        b.sessions.accountRemoved(token.id).joinAll()
                        removedAt.complete(TimeSource.Monotonic.markNow())
                    }
                },
            )
            b.network.stallCloses(CompletableDeferred())
            val (_, reader) = scope.pair(relay, showingDevice(), PairingNetwork(relay), b)

            withTimeout(PAIRING_TIMEOUT) { closed.await() }
            val closedIn = withTimeout(PAIRING_TIMEOUT) { removedAt.await() }.elapsedNow()
            assertTrue(closedIn < CUT, "The connection closed $closedIn after the removal.")
            assertIs<EnrollmentStep.Done>(reader.awaitEnd())
        }

    @Test
    fun `a lock while a pairing's last frames wait closes its connection at once`() = pairingTest { relay, scope ->
        val a = showingDevice()
        val closed = CompletableDeferred<Unit>()
        val unlocked = Job()
        val b = ReadingVault("B", relay, onClose = { closed.complete(Unit) }, unlocked = unlocked)
        // The relay stops reading B at its close.
        val closeStalled = CompletableDeferred<Unit>()
        b.network.beforeForward = { payload ->
            if (payload.first().toInt() == TYPE_CLOSE) {
                closeStalled.complete(Unit)
                awaitCancellation()
            }
            true
        }
        scope.pair(relay, a, PairingNetwork(relay), b)

        withTimeout(PAIRING_TIMEOUT) { closeStalled.await() }
        eventually { b.network.lastConnector().isDraining() }
        val lockedAt = TimeSource.Monotonic.markNow()
        unlocked.cancel()
        withTimeout(PAIRING_TIMEOUT) { closed.await() }
        val closedIn = lockedAt.elapsedNow()
        assertTrue(closedIn < CUT, "The connection closed $closedIn after the lock.")
    }

    @Test
    fun `an account removed while a recovery helper's last frames wait stops the helper, not done`() =
        pairingTest { relay, scope ->
            val host = firstDevice("H", type = AccountType.Shareable)
            val kit = RecoveryKit(testEnrolment.primitives).paper(checkNotNull(host.testAccount).draft.secrets.kitCode)
            val closed = CompletableDeferred<Unit>()
            val hNetwork = PairingNetwork(relay, onClose = { closed.complete(Unit) })
            // The relay stops answering the helper's WebSocket close: its connection drains.
            val closeStalled = CompletableDeferred<Unit>()
            hNetwork.beforeClose = {
                closeStalled.complete(Unit)
                awaitCancellation()
            }
            val shower = testPairings(host.manager, host.clock, host.sessions, relay, network = hNetwork)
                .showRecovery(host.accountId, "N", scope)
                .also { it.showCode() }
            val reader = ReadingVault("N", relay).pairings.recover(kit, "P", ScriptedPassword(PASSWORD_B).prompt, scope)
            scope.person(shower)
            scope.person(reader)
            reader.scanCode()
            withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
            reader.submitCode(shower.awaitCode())
            assertIs<EnrollmentStep.Done>(reader.awaitEnd())

            withTimeout(PAIRING_TIMEOUT) { closeStalled.await() }
            eventually { hNetwork.lastConnector().isDraining() }
            assertFalse(closed.isCompleted, "The connection closed before the removal.")
            withTimeout(CUT) { host.locked { host.sessions.accountRemoved(host.accountId) }.joinAll() }
            val end = assertIs<EnrollmentStep.Failed>(shower.awaitEnd())
            assertEquals(NativePairingException.Reason.STOPPED, (end.cause as? NativePairingException)?.reason)
            withTimeout(PAIRING_TIMEOUT) { closed.await() }
        }

    @Test
    fun `a removal ends a pairing watched whole ahead of its wait, so the pairing does not go on past it`() = realTime {
        val guard = NativePairingGuard(ACCOUNT_ID)
        val waiting = CompletableDeferred<Unit>()
        val wentOn = CompletableDeferred<Boolean>()
        // Unconfined: the pairing goes on in the thread that ends its wait, before that thread
        // does anything more, as a pairing that runs first would.
        val pairing = launch(Dispatchers.Unconfined) {
            try {
                guard.drain {
                    waiting.complete(Unit)
                    awaitCancellation()
                }
                wentOn.complete(true)
            } finally {
                wentOn.complete(false)
            }
        }
        guard.watch(device = Id.parseHex("01"), pairing = pairing)
        waiting.await()

        assertEquals(pairing, guard.accountRemoved(ACCOUNT_ID))
        assertFalse(wentOn.await(), "The pairing went on past its wait, which the removal cut.")
        assertTrue(guard.removed)
        assertTrue(pairing.isCancelled)
    }

    @Test
    @OptIn(InternalForInheritanceCoroutinesApi::class) // Pause the removal inside itself, without a production hook.
    fun `a recovery helper that registers its wait while a removal is under way ends stopped, not done`() = realTime {
        val guard = NativePairingGuard(ACCOUNT_ID)
        val stored = CompletableDeferred<Unit>()
        val end = CompletableDeferred<String>()
        // As a recovery helper: it stores the new device's last statement and leaves the room,
        // waits for its tail, and ends done; cancelled after a removal, it ends stopped.
        // Unconfined: it runs in the thread that lets it go on, before that thread goes on.
        val helper = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) {
            try {
                stored.await()
                guard.drain { awaitCancellation() }
                end.complete(DONE)
            } catch (e: CancellationException) {
                end.complete(if (guard.removed) STOPPED else CANCELLED)
                throw e
            }
        }
        // The removal pauses as it ends the pairing, after the flags it sets first: meanwhile
        // the helper stores the last device and registers its wait.
        val pairing = object : Job by helper {
            override fun cancel(cause: CancellationException?) {
                stored.complete(Unit)
                helper.cancel(cause)
            }
        }
        guard.watch(device = Id.parseHex("01"), pairing = pairing)
        helper.start()

        assertEquals(pairing, guard.accountRemoved(ACCOUNT_ID))
        assertEquals(STOPPED, end.await(), "The helper went on past its wait, under way to be cut.")
        assertTrue(helper.isCancelled)
    }

    @Test
    @OptIn(InternalForInheritanceCoroutinesApi::class) // Pause the removal inside itself, without a production hook.
    fun `a recovery helper whose wait ends by itself while a removal is under way ends stopped, not done`() = realTime {
        val guard = NativePairingGuard(ACCOUNT_ID)
        val stored = CompletableDeferred<Unit>()
        val end = CompletableDeferred<String>()
        // As a recovery helper: it stores the new device's last statement, finds its connection
        // wrote everything already, and returns done, before the removal cancels it.
        // Unconfined: it runs in the thread that lets it go on, before that thread goes on.
        val helper = launch(Dispatchers.Unconfined, start = CoroutineStart.LAZY) {
            val step = guard.runWatched(stopped = { STOPPED }, show = { end.complete(it) }) {
                stored.await()
                guard.drain { }
                DONE
            }
            end.complete(step)
        }
        // The removal pauses as it ends the pairing, after the flags it sets first: meanwhile
        // the helper stores the last device and returns.
        val pairing = object : Job by helper {
            override fun cancel(cause: CancellationException?) {
                stored.complete(Unit)
                helper.cancel(cause)
            }
        }
        guard.watch(device = Id.parseHex("01"), pairing = pairing)
        helper.start()

        assertEquals(pairing, guard.accountRemoved(ACCOUNT_ID))
        assertEquals(STOPPED, end.await(), "The helper ended done after a removal had begun.")
    }

    /**
     * Starts a pairing of [b] to the account of [a], whose pairings run on [aNetwork], with
     * both persons confirming.
     */
    private suspend fun CoroutineScope.pair(
        relay: TestRelay,
        a: SyncDevice,
        aNetwork: PairingNetwork,
        b: ReadingVault,
    ): Pair<KeyguardPairing, KeyguardPairing> {
        val shower = testPairings(a.manager, a.clock, a.sessions, relay, network = aNetwork)
            .show(a.accountId, "B", ScriptedPassword(PASSWORD_A).prompt, this)
            .also { it.showCode() }
        val reader = b.pairings.read(PairingPurpose.AddDevice, "A", ScriptedPassword(PASSWORD_B).prompt, this)
        person(shower)
        person(reader)
        reader.scanCode()
        withTimeout(PAIRING_TIMEOUT) { reader.step.first { it == EnrollmentStep.Scanning } }
        reader.submitCode(shower.awaitCode())
        return shower to reader
    }

    /** The relay stops reading the stream closes of [this], once [stalled] completes. */
    private fun PairingNetwork.stallCloses(stalled: CompletableDeferred<Unit>) {
        beforeForward = { payload ->
            if (payload.first().toInt() == TYPE_CLOSE) {
                stalled.complete(Unit)
                awaitCancellation()
            }
            true
        }
    }

    /** The type of the stream frame in [frame], a frame the relay hands over; null for any other. */
    private fun streamType(frame: Frame): Int? = (frame as? Frame.Binary)
        ?.let { RelayCodec.decodeBinary(it.data) }
        ?.payload
        ?.firstOrNull()
        ?.toInt()

    private inline fun pairingTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
        val relay = TestRelay()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            block(relay, scope)
        } finally {
            scope.cancel()
        }
    }

    private companion object {
        const val ACCOUNT_ID = "account"

        // How the helper of a test ends.
        const val DONE = "done"
        const val STOPPED = "stopped"
        const val CANCELLED = "cancelled"

        /** The stream frame that closes a stream. */
        const val TYPE_CLOSE = 4

        /** How long the relay takes to read B's close. */
        const val SLOW_CLOSE_MS = 300L

        /** Well under the drain bound of a connection. */
        val CUT = 1.seconds
    }
}
