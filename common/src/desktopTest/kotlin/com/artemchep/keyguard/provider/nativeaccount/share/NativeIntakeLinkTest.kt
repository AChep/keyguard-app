package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.session.eventually
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayQueues
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.link.FAST_LINK_TIMINGS
import com.artemchep.keyguard.provider.nativeaccount.link.LinkedVault
import com.artemchep.keyguard.provider.nativeaccount.link.nameOf
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceIssue
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.leaving
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.nextIntakeDay
import com.artemchep.keyguard.provider.nativeaccount.sync.queueWithRefusedChanges
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/**
 * The links of a shareable account and the intake: a device whose own share is used up by what it
 * sent that was refused is not dialled nor listened for again that day, by the link with the test's
 * clock, and is the next; a host's removal still reaches a device through the mailbox that day; and a
 * session a statement stopped is followed by another at once, while one that ended any other way
 * waits its back-off. Each link's pauses are the test's own
 * ([com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkTimings.pause]).
 */
class NativeIntakeLinkTest {
    @Test
    fun `a spent sender is neither dialled nor listened for that day through the link, and is the next`() = realTime {
        val cast = spentAnn()
        val polls = AtomicInteger()
        val timings = FAST_LINK_TIMINGS.copy(
            spentPollMs = SPENT_POLL_MS,
            pause = { ms ->
                if (ms == SPENT_POLL_MS) polls.incrementAndGet()
                delay(ms)
            },
        )
        val relay = TestRelay()
        val host = LinkedVault(cast.h1, relay, timings = timings)
        val ann = LinkedVault(cast.a1, relay)
        try {
            val started = cast.h1.sessions.started(cast.h1.accountId)
            host.hold()
            ann.hold()
            val anns = noteRow("Ann's, while her device is spent")
            cast.a1.saved(NativeChange.NewItem(anns, cast.family.toString()))
            // The room of Ann's device waits for the day to change, poll after poll.
            eventually { polls.get() >= SPENT_POLLS }
            assertEquals(started, cast.h1.sessions.started(cast.h1.accountId), "A session with a spent sender ran.")
            assertNull(cast.h1.nameOf(anns.cipherId))
            val issues = host.links.diagnostics.observe(cast.h1.accountId, assertNotNull(host.link()))
            val pause = assertIs<NativeDeviceIssue.DailyLimit>(issues.first().getValue(cast.a1.device))
            assertEquals(cast.h1.device, pause.local)
            assertEquals(nextIntakeDay(cast.h1.now), pause.reset)
            assertEquals(setOf(cast.a1.device), issues.first().keys)
            val betweenLeases = host.links.diagnostics.observe(cast.h1.accountId, link = null)
            assertEquals(mapOf(cast.a1.device to pause.copy(relayAvailable = false)), betweenLeases.first())
            // The next day it is dialled again, and what it brings is taken.
            cast.h1.now += 1.days
            eventually { cast.h1.nameOf(anns.cipherId) == "Ann's, while her device is spent" }
            assertTrue(issues.first().isEmpty())
            assertTrue(betweenLeases.first().isEmpty())
        } finally {
            host.close()
            ann.close()
        }
    }

    @Test
    fun aPausedSenderWithARefusedMessageDoesNotPromiseRelayDelivery() = realTime {
        val cast = spentAnn()
        val host = cast.h1
        val mail = TestMail()
        val queue = host.queueWithRefusedChanges(mail, cast.a1, cast.family.toString())
        val timings = FAST_LINK_TIMINGS.copy(leaveGraceMs = WAIT_MILLIS)
        LinkedVault(host, mail.relay, timings = timings, queues = KeyguardRelayQueues { queue }).use { local ->
            local.hold()
            eventually { local.link() != null }
            val link = assertNotNull(local.link())
            assertNotNull(link.awaitFirstRound())
            val issues = local.links.diagnostics.observe(host.accountId, link)
            val peer = cast.a1.device
            assertTrue(assertIs<NativeDeviceIssue.DailyLimit>(issues.first()[peer]).relayAvailable)
            assertFalse(link.leaveDue())
            val both = issues.first()
            assertEquals(setOf(peer), both.keys)
            assertFalse(assertIs<NativeDeviceIssue.DailyLimit>(both[peer]).relayAvailable)
            host.now += 1.days
            assertEquals(mapOf(peer to NativeDeviceIssue.RelaySize(host.device)), issues.first())
        }
    }

    @Test
    fun lockingRetiresAnOpenPauseEvenWhenNoLinkIsRunning() = realTime {
        val cast = spentAnn()
        val id = cast.h1.accountId
        LinkedVault(cast.h1, TestRelay()).use { vault ->
            val prior = vault.links.diagnostics.observe(id, link = null)
            val observations = prior.produceIn(this)
            try {
                assertEquals(setOf(cast.a1.device), withTimeout(SYNC_BOUND_MS) { observations.receive() }.keys)
                assertNull(vault.link())
                vault.lock()
                assertTrue(withTimeout(SYNC_BOUND_MS) { observations.receive() }.isEmpty())
                assertTrue(prior.first().isEmpty())
                vault.unlock()
                assertTrue(vault.links.diagnostics.observe(id, link = null).first().isEmpty())
            } finally {
                observations.cancel()
            }
        }
    }

    @Test
    fun `a spent peer does not end presence grace or hold up a healthy exchange`() = realTime {
        val cast = spentAnn()
        val host = cast.h1
        val relay = TestRelay()
        LinkedVault(host, relay).use { local ->
            LinkedVault(cast.a1, relay).use { spent ->
                local.hold()
                spent.hold()
                eventually { local.link()?.rooms?.value?.get(cast.a1.device)?.present == true }
                val link = assertNotNull(local.link())
                val waiting = async(start = CoroutineStart.UNDISPATCHED) { link.awaitSettled() }
                assertTrue(waiting.isActive, "Spent presence consumed the grace period.")
                LinkedVault(cast.h2, relay).use { healthy ->
                    healthy.hold()
                    assertTrue(withTimeout(SYNC_BOUND_MS) { waiting.await() })
                    assertTrue(withTimeout(SYNC_BOUND_MS) { local.links.exchange(host.accountId) })
                    assertFalse(host.sessions.isOpen(host.accountId, cast.a1.device))
                }
            }
        }
    }

    @Test
    fun `spent presence alone is not progress but a forced leave and new mail still work`() = realTime {
        val cast = spentAnn()
        val host = cast.h1
        val mail = TestMail()
        val timings = FAST_LINK_TIMINGS.copy(presenceGraceMs = 250L, leaveGraceMs = WAIT_MILLIS)
        LinkedVault(host, mail.relay, timings = timings).use { local ->
            LinkedVault(cast.a1, mail.relay, timings = timings).use { spent ->
                local.hold()
                spent.hold()
                eventually { local.link()?.rooms?.value?.get(cast.a1.device)?.present == true }
                val link = assertNotNull(local.link())
                assertNotNull(link.awaitFirstRound())
                host.saved(NativeChange.NewItem(noteRow("Outgoing"), cast.family.toString()))
                assertFalse(withTimeout(SYNC_BOUND_MS) { local.links.exchange(host.accountId) })
                assertTrue(mail.slot(host, cast.a1).isNotEmpty())
                val item = noteRow("Incoming")
                cast.h2.saved(NativeChange.NewItem(item, cast.family.toString()))
                mail.put(cast.h2, host, leftItems(cast.h2, host))
                assertTrue(withTimeout(SYNC_BOUND_MS) { local.links.exchange(host.accountId) })
                assertEquals("Incoming", host.nameOf(item.cipherId))
                assertFalse(link.needsSettlement())
                assertFalse(link.exchangeDone(newMail = false))
            }
        }
    }

    @Test
    fun `a new day during settlement brings a still present sender back into the final check`() = realTime {
        val cast = spentAnn()
        val host = cast.h1
        val relay = TestRelay()
        val resumeDial = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        val resumeRead = CompletableDeferred<Unit>()
        val timings = FAST_LINK_TIMINGS.copy(
            spentPollMs = SPENT_POLL_MS,
            pause = { ms -> if (ms == SPENT_POLL_MS) resumeDial.await() else delay(ms) },
        )
        val local = LinkedVault(host, relay, timings = timings)
        val spent = LinkedVault(cast.a1, relay)
        val healthy = LinkedVault(cast.h2, relay)
        try {
            host.onBundleRead = { peer, _ ->
                if (peer == cast.h2.device) {
                    reading.complete(Unit)
                    resumeRead.await()
                }
            }
            cast.h2.saved(NativeChange.NewItem(noteRow("Before midnight"), cast.family.toString()))
            local.hold()
            spent.hold()
            eventually { local.link()?.rooms?.value?.get(cast.a1.device)?.present == true }
            healthy.hold()
            withTimeout(WAIT_MILLIS) { reading.await() }
            val link = assertNotNull(local.link())
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { link.awaitSettled() }
            host.now += 1.days
            resumeRead.complete(Unit)
            eventually { host.sessions.isSettled(host.accountId, cast.h2.device) }
            assertTrue(link.needsSettlement())
            assertFalse(link.exchangeDone(newMail = true))
            assertTrue(waiting.isActive)
            resumeDial.complete(Unit)
            assertTrue(withTimeout(SYNC_BOUND_MS) { waiting.await() })
            assertTrue(host.sessions.isOpen(host.accountId, cast.a1.device))
            // A late frame can make a live session busy again after the link's final check.
            eventually {
                host.sessions.isSettled(host.accountId, cast.a1.device) && link.exchangeDone(newMail = false)
            }
        } finally {
            resumeRead.complete(Unit)
            resumeDial.complete(Unit)
            host.onBundleRead = { _, _ -> }
            local.close()
            spent.close()
            healthy.close()
        }
    }

    private suspend fun spentAnn(): Cast {
        val cast = cast()
        settleRecorded(cast.devices)
        cast.h1.intakeLimits = IntakeLimits(entries = SMALL_SHARE)
        cast.h1.restart()
        cast.h1.now += 1.days
        spend(sender = cast.a1, receiver = cast.h1)
        return cast
    }

    @Test
    fun `a host's removal reaches a device through the mailbox the day the host's device is spent there`() {
        val cast = cast()
        settleRecorded(cast.devices)
        cast.a1.intakeLimits = IntakeLimits(hostStatements = SMALL_SHARE, entries = SMALL_SHARE)
        cast.a1.restart()
        cast.a1.now += 1.days
        runBlocking { spend(sender = cast.h1, receiver = cast.a1) }
        cast.a1.useUp(cast.host, IntakeKind.Statements, SMALL_SHARE)
        // The host cuts Cy's device, and its device leaves A1 the removal.
        val cut = cast.h1.hostRemove(RemovalTarget.DeviceCut(cast.c1.device))
        val leaving = leaving(
            giver = cast.h1,
            receiver = cast.a1,
            statements = { owed -> owed.filter { it == cut } },
            entries = { emptyList() },
        )
        val items = leaving.items.map { makeItem(cast.h1, cast.a1, it.bundle) }
        assertTrue(items.isNotEmpty())
        val mail = TestMail()
        mail.put(cast.h1, cast.a1, items)
        val fetch = NativeMailboxFetch(cast.a1.manager, cast.a1.primitives, cast.a1.sessions, cast.a1.clock)
        runBlocking { fetch.round(cast.a1.accountId, mail.mailbox, mail.ticket, mail.limits) }
        assertTrue(cut in cast.a1.locked { cast.a1.store().statements().statements.keys })
        assertTrue(mail.slot(cast.h1, cast.a1).isEmpty())
        // Still spent there: no session with the host's device that day.
        assertTrue(cast.a1.sessions.isSpent(cast.a1.accountId, cast.h1.device))
    }

    @Test
    fun `a session a statement stopped is dialled again at once, one that ended another way waits its back-off`() =
        realTime {
            val cast = cast()
            settleRecorded(cast.devices)
            // The device that dials: the other side listens, and only the dialling side pauses
            // between sessions alone (its back-off), with no newer stream to wait for meanwhile.
            val (dialler, listener) = if (cast.h1.device < cast.h2.device) cast.h1 to cast.h2 else cast.h2 to cast.h1
            // Each pause of the dialler, with how many sessions it had started then.
            val pauses = CopyOnWriteArrayList<Pair<Long, Long>>()
            val timings = FAST_LINK_TIMINGS.copy(
                pause = { ms ->
                    pauses += dialler.sessions.started(dialler.accountId) to ms
                    delay(ms)
                },
            )
            val relay = TestRelay()
            val dialling = LinkedVault(dialler, relay, timings = timings)
            val listening = LinkedVault(listener, relay, timings = FAST_LINK_TIMINGS.copy(responderRetryMs = 20L))
            try {
                dialling.hold()
                listening.hold()
                val first = noteRow("Before")
                dialler.saved(NativeChange.NewItem(first, cast.family.toString()))
                eventually { listener.nameOf(first.cipherId) == "Before" }
                // The listener's driver stops at the next bundle; its reader, once its queue is
                // full; then the stream: the dialler's writer holds frames it was given.
                val gate = CompletableDeferred<Unit>()
                listener.onBundleRead = { _, _ -> gate.await() }
                val many = (1..BIG_ITEMS).map { noteRow("Big $it", notes = bigNotes(it)) }.toMutableList()
                many.chunked(BIG_ITEMS_SAVED_AT_ONCE).forEach { chunk ->
                    dialler.saved(*chunk.map { NativeChange.NewItem(it, cast.family.toString()) }.toTypedArray())
                }
                // Until the writer is stopped by the stream, and not merely busy: a statement that
                // finds no frame waiting closes nothing, and no session would begin again.
                while (!writerIsHeld(dialler, listener)) {
                    check(many.size < BIG_ITEMS_MOST) { "The writer never came to a stop: ${many.size} items." }
                    val more = (1..BIG_ITEMS_SAVED_AT_ONCE)
                        .map { noteRow("More ${many.size + it}", notes = bigNotes(it)) }
                    many += more
                    dialler.saved(*more.map { NativeChange.NewItem(it, cast.family.toString()) }.toTypedArray())
                }
                // A statement taken meanwhile: what was made before it goes nowhere, the session ends restated.
                val restated = dialler.sessions.started(dialler.accountId)
                withTimeout(WAIT_MILLIS) { async { dialler.hostCreate("Meanwhile") }.await() }
                listener.onBundleRead = { _, _ -> }
                gate.complete(Unit)
                val again = withTimeoutOrNull(WAIT_MILLIS) {
                    while (dialler.sessions.started(dialler.accountId) <= restated) delay(POLL_MILLIS)
                }
                val waiting = dialler.sessions.backlog(dialler.accountId, listener.device)
                assertNotNull(again, "No session began again: frames waiting $waiting, pauses $pauses")
                eventually { many.all { listener.nameOf(it.cipherId) != null } }
                assertTrue(pauses.none { it.first == restated }, "It paused after a restated session: $pauses")
                // The listener goes away: that session ends another way, and the dialler waits its back-off.
                val other = dialler.sessions.started(dialler.accountId)
                listening.lock()
                eventually { pauses.any { it.first == other } }
            } finally {
                listener.onBundleRead = { _, _ -> }
                dialling.close()
                listening.close()
            }
        }

    /** Whether frames wait for the stream of [device] to [peer], and the same number look after look. */
    private suspend fun writerIsHeld(
        device: SyncDevice,
        peer: SyncDevice,
    ): Boolean {
        var last = -1L
        var same = 0
        repeat(HELD_LOOKS_MOST) {
            val now = device.sessions.backlog(device.accountId, peer.device)?.first ?: 0L
            same = if (now > 0L && now == last) same + 1 else 0
            if (same >= HELD_LOOKS) return true
            last = now
            delay(POLL_MILLIS)
        }
        return false
    }

    /**
     * [sender] hands [receiver] rows that do not read, until its own share there is used up and
     * the session ends as [NativeSessionEnd.SenderSpent]; [receiver] remembers it while it runs.
     */
    private suspend fun spend(
        sender: SyncDevice,
        receiver: SyncDevice,
    ) = coroutineScope {
        var injected = 0
        val refused = garbage(Bundle())
        val running = link(sender, receiver, AtomicLong()) { message ->
            val again = message !is SessionMessage.Hello && injected < HANDED_AGAIN
            if (again) injected += 1
            val more = if (again) List(COPIES_AT_ONCE) { refused } else emptyList()
            listOf(message) + more.map { SessionMessage.BundlePart(it, more = false) }
        }
        try {
            withTimeout(WAIT_MILLIS) {
                while (running.ends[receiver.name] == null) delay(POLL_MILLIS)
            }
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertEquals(NativeSessionEnd.SenderSpent, running.ends[receiver.name])
        assertTrue(receiver.sessions.isSpent(receiver.accountId, sender.device))
    }

    private companion object {
        const val SMALL_SHARE = 4_000L
        const val SPENT_POLL_MS = 37L
        const val SPENT_POLLS = 5
        const val WAIT_MILLIS = 30_000L
        const val SYNC_BOUND_MS = 8_000L
        const val HANDED_AGAIN = 4
        const val COPIES_AT_ONCE = 8
        const val POLL_MILLIS = 10L
        const val BIG_ITEMS = 60
        const val BIG_ITEMS_MOST = 400
        const val HELD_LOOKS = 30
        const val HELD_LOOKS_MOST = 300
        const val BIG_ITEMS_SAVED_AT_ONCE = 10
    }
}

private const val BIG_NOTES = 180_000
private const val LETTERS = 26

/** Notes that do not compress, of [BIG_NOTES] characters. */
private fun bigNotes(seed: Int): String {
    val random = kotlin.random.Random(seed)
    return String(CharArray(BIG_NOTES) { 'a' + random.nextInt(LETTERS) })
}
