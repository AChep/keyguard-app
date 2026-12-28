package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.network.NetworkCheckpoint
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.ok
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.command
import com.artemchep.keyguard.provider.nativeaccount.share.commandNow
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit

/**
 * A live session hands, of a signer whose rows differ, only what the peer's row proves it lacks
 * (`give.GiverState.provenHeld`); a statement with a row toward the peer still to be left goes as
 * it did, and its row goes once it was written.
 */
@Suppress("TooManyFunctions") // One test for each case of the delta, and the helpers that set them up.
class NativeStatementDeltaTest {
    private val host = shareableHost()
    private val family = host.hostCreate("Family")
    private val reader = inviteGuest(host, "Reader")

    @AfterTest
    fun close() {
        reader.driver.close()
        host.driver.close()
    }

    /** Both devices hold the same, and what their streams were given is forgotten. */
    private fun settled() {
        handOver(host, reader)
        sync()
        host.givenMessages.clear()
        reader.givenMessages.clear()
    }

    private fun sync() = runBlocking {
        val counter = AtomicLong()
        val running = link(host, reader, counter)
        try {
            awaitQuiet(counter, running)
            running.awaitOpenAndSettled()
        } finally {
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertEquals(host.statementIds(), reader.statementIds())
    }

    /** The host's statement rows toward the reader: only one of [id], where [queued]. */
    private fun queueOnly(
        id: Id,
        queued: Boolean,
    ) = host.locked { database ->
        val outbox = NativeOutbox(database, host.accountId)
        outbox.remove(reader.device, NativeOutboxIds(statements = outbox.rows(reader.device).statements))
        if (queued) outbox.add(reader.device, NativeOutboxIds(statements = listOf(id)), host.now.toEpochMilliseconds())
    }

    private fun queuedToReader(id: Id): Boolean = host.outbox(reader.device).any { id.toString().uppercase() in it }

    @Test
    fun `one grant of the host crosses alone and the guest hands nothing back`() {
        settled()
        val before = host.statementIds()
        host.hostGrant(family, reader.person, GrantLevel.View)
        val grant = host.statementIds() - before
        assertEquals(1, grant.size)
        sync()
        assertEquals(grant.toList(), host.handed(reader))
        assertEquals(emptyList(), reader.handed(host))
    }

    @Test
    fun `a restored guest device is handed exactly what it lost`() {
        settled()
        val checkpoint = NetworkCheckpoint(reader)
        val before = host.statementIds()
        repeat(LOST) { host.hostCreate("Lost $it") }
        val lost = host.statementIds() - before
        sync()
        val now = reader.now
        checkpoint.restore()
        reader.now = now
        assertEquals(before, reader.statementIds())
        host.givenMessages.clear()
        sync()
        assertEquals(lost, host.handed(reader).toSet())
        assertEquals(LOST, host.handed(reader).size)
    }

    @Test
    fun `a statement queued toward the peer crosses although the peer holds it and without the row it does not`() {
        settled()
        for (queued in listOf(true, false)) {
            // The reader takes it and one after it by hand, which leave the host's rows as the test sets
            // them: a tip the reader shows never goes, a statement behind it may.
            val held = host.hostCreate("Held while $queued")
            host.hostCreate("Shown while $queued")
            handOver(host, reader)
            queueOnly(held, queued)
            val newer = host.hostCreate("Newer while $queued")
            host.givenMessages.clear()
            sync()
            val expected = if (queued) setOf(held, newer) else setOf(newer)
            assertEquals(expected, host.handed(reader).toSet(), "With the row queued: $queued")
            assertTrue(!queuedToReader(held) && !queuedToReader(newer), "A row stayed, queued: $queued")
        }
    }

    @Test
    fun `a statement spared on a live session goes in none of its plans and the later ones cross`() {
        settled()
        // The reader takes both by hand, the first behind the second; no row of either stays queued.
        val held = host.hostCreate("Held")
        host.hostCreate("Shown")
        handOver(host, reader)
        queueOnly(held, queued = false)
        val newer = host.hostCreate("Newer")
        host.givenMessages.clear()
        val later = runBlocking {
            val counter = AtomicLong()
            val running = link(host, reader, counter)
            try {
                awaitQuiet(counter, running)
                running.awaitOpenAndSettled()
                assertEquals(listOf(newer), host.handed(reader))
                // The host takes more while the session runs: its next plan hands them.
                val later = List(LOST) { host.hostCreateNow("Later $it") }
                awaitQuiet(counter, running)
                running.awaitOpenAndSettled()
                later
            } finally {
                running.jobs.forEach { it.cancelAndJoin() }
            }
        }
        assertEquals(host.statementIds(), reader.statementIds())
        assertEquals(listOf(newer) + later, host.handed(reader))
    }

    @Test
    fun `a statement the peer asked for past a slice's page goes at its place and is not handed again`() {
        settled()
        // The reader takes both by hand, the first behind the second; no row of either stays queued.
        val held = host.hostCreate("Held")
        host.hostCreate("Shown")
        handOver(host, reader)
        queueOnly(held, queued = false)
        val newer = host.hostCreate("Newer")
        val ends = reader.endsToward(host)
        val ask = Ask(AskKind.Statement, held)
        val peerHas = PeerHas()
        // The reader asked for it, and the ask waits past this slice's page: the list carries it.
        val first = host.sliceToward(reader, ends, peerHas, pending = listOf(ask))
        assertEquals(listOf(held, newer), first.ids.statements)
        // The host takes more and plans again; the ask is tried now and sends nothing more.
        val later = List(2) { host.hostCreate("Later $it") }
        val next = host.sliceToward(reader, ends, peerHas, peerAsks = listOf(ask))
        assertEquals(later, next.ids.statements)
        assertTrue(ask in next.answered)
        assertEquals(0L, next.answerBytes)
    }

    @Test
    fun `a purge the peer lacks goes alone although an earlier statement is queued toward it`() {
        val row = noteRow("Purged")
        host.saved(NativeChange.NewItem(row, family.toString()))
        settled()
        // The reader takes both by hand, the first behind the second, and the first stays queued toward it.
        val held = host.hostCreate("Held")
        host.hostCreate("Shown")
        handOver(host, reader)
        queueOnly(held, queued = true)
        val purge = host.hostPurge(row.cipherId)
        host.givenMessages.clear()
        sync()
        assertEquals(listOf(purge), host.handed(reader))
    }

    @Test
    fun `a silent peer leaves the device behind waiting until the deadline and then its list goes`() {
        settled()
        val time = reader.standStill()
        host.signAhead(reader)
        val waits = reader.waits()
        silentPeer(host, reader) {
            waits.await()
            // Its clock stands still: however long it waits in real time, nothing of the host's goes.
            delay(QUIET_MILLIS)
            assertEquals(emptyList(), reader.handed(host))
            time.pass(PAST_DEADLINE_MILLIS)
            while (reader.handed(host).isEmpty()) delay(POLL_MILLIS)
        }
        assertEquals(reader.hostStatements(), reader.handed(host).toSet())
    }

    @Test
    fun `while the statements wait a removal of the host the peer lacks crosses at once`() {
        val second = pairDevice(host, "H2")
        val cut = pairDevice(host, "H3")
        handOver(host, second)
        handOver(host, reader)
        val removal = host.hostRemove(RemovalTarget.DeviceCut(cut.device))
        handOver(host, reader)
        second.signAhead(reader)
        reader.standStill()
        val waits = reader.waits()
        val first = CompletableDeferred<List<Id>>()
        reader.onGiven = { message ->
            if (message is SessionMessage.BundlePart && message.bundle.statements.isNotEmpty()) {
                first.complete(reader.statementsOf(message))
            }
        }
        try {
            silentPeer(second, reader) {
                waits.await()
                while (removal !in second.statementIds()) delay(POLL_MILLIS)
                // Alone, ahead of the list: the clock stood still, so only the plan that waits could hand it.
                assertEquals(listOf(removal), first.await())
            }
        } finally {
            second.driver.close()
            cut.driver.close()
        }
    }

    private companion object {
        const val LOST = 3
        const val QUIET_MILLIS = 500L
        const val POLL_MILLIS = 20L
        const val PAST_DEADLINE_MILLIS = 1_000L
    }
}

private fun SyncDevice.statementIds(): Set<Id> = locked { store().statements().statements.keys }

/** The ids of the statements [this] device's sessions gave [to]'s stream, in order. */
private fun SyncDevice.handed(to: SyncDevice): List<Id> = givenMessages
    .filter { it.first == to.device }
    .map { it.second }
    .filterIsInstance<SessionMessage.BundlePart>()
    .flatMap { statementsOf(it) }

/** The ids of the statements of [part]. */
private fun SyncDevice.statementsOf(part: SessionMessage.BundlePart): List<Id> =
    part.bundle.statements.map { Statements(primitives).read(it.toByteArray()).ok().id }

/** [this] host purges the item [cipherId] through the app's command: the purge's id. */
private fun SyncDevice.hostPurge(cipherId: String): Id {
    val answer = command { database, seed, now, after ->
        purge(database, accountId, emptyList(), seed, now, withoutRevision = listOf(cipherId), after = after)
    }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.single()
}

/**
 * One slice of a new plan of [this] device toward [peer], whose ends are [ends], as a session
 * makes it with [peerAsks] tried and [pending] waiting; recorded in [peerHas] as given.
 */
private fun SyncDevice.sliceToward(
    peer: SyncDevice,
    ends: Ends,
    peerHas: PeerHas,
    peerAsks: List<Ask> = emptyList(),
    pending: List<Ask> = emptyList(),
): NativeHandOverMade = locked { database ->
    database.transactionWithResult {
        val handing = NativeHanding(primitives)
        val store = checkNotNull(handing.storeOf(database, accountId))
        val plan = handing.plan(database, accountId, peer.device, ends, emptySet(), peerHas, store = store)
        checkNotNull(plan)
        val made = handing.slice(
            database, store, plan, Int.MAX_VALUE, peerAsks, peerHas,
            answersLeft = Long.MAX_VALUE, askRoom = Int.MAX_VALUE, paddedBytes = null, pending = pending.asSequence(),
        )
        checkNotNull(made).also { plan.handed(it, peerHas) }
    }
}

/** [this] host makes a collection named [name] through the app's command, from a coroutine; its id. */
private suspend fun SyncDevice.hostCreateNow(name: String): Id {
    val answer = commandNow { database, seed, now, after ->
        createCollection(database, accountId, name, seed, now, after)
    }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.first()
}

/** A clock for a device's sessions that stands still until the test moves it on. */
private class StillTime : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
    private val at = AtomicLong()

    override fun read(): Long = at.get()

    fun pass(millis: Long) {
        at.addAndGet(millis)
    }
}

/** [this] device's sessions run on a clock that stands still: no wait of theirs is over by itself. */
private fun SyncDevice.standStill(): StillTime = StillTime().also {
    fetchTimeSource = it
    restart()
}

/** [this] host's device signs until it holds two or more of the host's statements [waiting] lacks. */
private fun SyncDevice.signAhead(waiting: SyncDevice) {
    while (hostStatements().size <= waiting.hostStatements().size + 1) hostCreate("Ahead")
}

/** The ids of the host's statements [this] device holds. */
private fun SyncDevice.hostStatements(): Set<Id> = locked {
    val held = store().statements()
    held.statements.values.filter { it.by == held.account.host }.mapTo(HashSet()) { it.id }
}

/** A session of [silent] and [waiting] in which no bundle of [silent]'s arrives, while [block] runs. */
private fun silentPeer(
    silent: SyncDevice,
    waiting: SyncDevice,
    block: suspend () -> Unit,
) = runBlocking {
    val running = link(silent, waiting, AtomicLong(), tamper = { message ->
        if (message is SessionMessage.BundlePart) emptyList() else listOf(message)
    })
    try {
        withTimeout(WAIT_TIMEOUT_MILLIS) { block() }
    } finally {
        running.jobs.forEach { it.cancelAndJoin() }
    }
}

/** [this] device planned a hand-over that waits for the peer: completed once one is. */
private fun SyncDevice.waits(): CompletableDeferred<NativeHandOverPlan> = CompletableDeferred<NativeHandOverPlan>()
    .also { waits -> onPlanned = { _, plan -> if (plan.plan.deferredRepair) waits.complete(plan) } }

private const val WAIT_TIMEOUT_MILLIS = 20_000L
