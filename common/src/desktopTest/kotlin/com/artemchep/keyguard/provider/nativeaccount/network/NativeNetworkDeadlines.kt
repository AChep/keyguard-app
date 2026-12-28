package com.artemchep.keyguard.provider.nativeaccount.network

import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkTimings
import com.artemchep.keyguard.provider.nativeaccount.link.awaitSynced
import com.artemchep.keyguard.provider.nativeaccount.link.nameOf
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Exercise the foreground and one-shot link lifecycles on real time with the shipping waits. */
internal fun manualDeadlines() = realTime {
    val timings = NativeLinkTimings()
    val relay = TestRelay()
    val a = firstDevice()
    val b = pairDevice(a, "B")
    val devices = listOf(a, b)
    try {
        LinkedVault(a, relay, timings = timings).use { va ->
            LinkedVault(b, relay, timings = timings).use { vb ->
                val alone = TimeSource.Monotonic.markNow()
                assertFalse(va.links.exchange(a.accountId))
                val grace = timings.presenceGraceMs.milliseconds
                assertTrue(alone.elapsedNow() in grace - 100.milliseconds..grace + 5.seconds)
                eventually { va.wireOf().open.get() == 0 }

                // A later peer requires a new pass. A peer arriving inside that pass's grace
                // gets to finish, even though the session may take longer than the grace.
                val note = noteRow("During grace")
                b.saved(NativeChange.NewItem(note))
                val joins = va.wireOf().joins.get()
                val attempt = async { va.links.exchange(a.accountId) }
                eventually { va.wireOf().joins.get() > joins }
                delay(timings.presenceGraceMs - 1_000)
                val hold = vb.hold()
                assertTrue(attempt.await())
                assertEquals(note.name, a.nameOf(note.cipherId))
                eventually { va.wireOf().open.get() == 0 }

                hold.cancelAndJoin()
                eventually { vb.wireOf().open.get() == 0 }
                stalledExchange(va, vb, timings)
            }
        }
    } finally {
        devices.forEach {
            it.driver.close()
            it.blobRoot.toFile().deleteRecursively()
        }
    }
}

private suspend fun stalledExchange(
    va: LinkedVault,
    vb: LinkedVault,
    timings: NativeLinkTimings,
) = coroutineScope {
    val a = va.device
    val b = vb.device
    val stalled = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    vb.wireOf().beforeForward = { packet ->
        if (packet.size > 24 * 1024) {
            stalled.complete(Unit)
            resume.await()
        }
        true
    }
    val large = noteRow("Delayed", notes = "d".repeat(180_000))
    b.saved(NativeChange.NewItem(large))
    val next = vb.hold()
    val started = TimeSource.Monotonic.markNow()
    val deadline = timings.exchangeDeadlineMs.milliseconds
    val stuck = async { va.links.exchangeResult(a.accountId) }
    try {
        withTimeout(15.seconds) { stalled.await() }
        val outcome = withTimeout(deadline + 8.seconds) { stuck.await() }
        val elapsed = started.elapsedNow()
        assertFalse(outcome.done)
        assertTrue(elapsed in deadline - 200.milliseconds..deadline + 8.seconds, "Elapsed $elapsed")
        assertNull(a.nameOf(large.cipherId))
        eventually { va.link() == null && va.wireOf().open.get() == 0 }
    } finally {
        resume.complete(Unit)
    }
    // Slow down the first six large packets of the retry. The same 45 s bound
    // must let an active receiver finish on its original connection.
    var paced = 0
    vb.wireOf().beforeForward = { packet ->
        if (packet.size > 24 * 1024 && paced < 6) {
            paced++
            delay(8.seconds)
        }
        true
    }
    val retry = TimeSource.Monotonic.markNow()
    val dials = va.wireOf().dials.get()
    assertTrue(va.links.exchange(a.accountId))
    assertTrue(retry.elapsedNow() > deadline)
    assertEquals(dials + 1, va.wireOf().dials.get())
    assertEquals(large.name, a.nameOf(large.cipherId))
    awaitSynced(a, b)
    next.cancelAndJoin()
    eventually { vb.wireOf().open.get() == 0 && va.wireOf().open.get() == 0 }
}
