package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RelayNames
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.PacedRelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxError
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueue
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueBatchLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxQueueLimits
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudget
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueEntry
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueItem
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueuePriority
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueResult
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueYielded
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.link.hasLinkCandidate
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.share.useUp
import com.artemchep.keyguard.provider.nativeaccount.store.decodeIds
import com.artemchep.keyguard.provider.nativeaccount.store.encodeIds
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Every round reads the active givers first. Inactive givers rotate from the last slot read,
 * regardless of when they were last seen or removed. Each is due within
 * [NATIVE_FETCH_SILENT_SPAN_MS]. The tests check both the plan and rounds using real stores with
 * the test relay.
 */
@Suppress("TooManyFunctions", "LargeClass") // One test for each part of the order, and what they share.
class NativeMailboxFetchOrderTest {
    private val mail = TestMail()

    private val closing = mutableListOf<SyncDevice>()

    @AfterTest
    fun close() {
        closing.forEach { it.driver.close() }
    }

    // ------------------------------------------------------------------------ the plan

    @Test
    fun `the active givers come first, then a window of those that are not active`() {
        val now = 1_800_000_000_000L
        val random = Random(4)
        val active = List(3) { giver(random) }
        val notActive = List(300) { giver(random) }
        val inputs = inputsOf(active, notActive)

        val plan = inputs.plan(now, NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST, unit = 1)

        assertEquals(active.map { it.id }.sorted(), plan.active.map { it.id })
        // With no rotation yet, a whole one is due: as many as a round reads, from the first by id.
        assertEquals(300, plan.silent)
        assertEquals(notActive.map { it.id }.sorted().take(NATIVE_FETCH_SILENT_MOST), plan.window.map { it.id })
    }

    /**
     * 70 givers that are not active, each removed or met just now: a round a quarter of an hour
     * after the rotation caught up reads one of them, not every one; a round a day later reads
     * every one, from the one after the last read.
     */
    @Test
    fun `a giver removed or met lately is read by the daily rotation, not every round`() {
        val now = 1_800_000_000_000L
        val random = Random(8)
        val notActive = List(70) { giver(random) }.sortedBy { it.id }
        val cursor = NativeFetchCursor(notActive[9].id, now - 15.minutes.inWholeMilliseconds)
        val soon = inputsOf(emptyList(), notActive, cursor)
            .plan(now, NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST, unit = 1)
        // 70 × 15 / 1,440 is less than one: one is due, the one after the last read.
        assertEquals(listOf(notActive[10].id), soon.window.map { it.id })
        val later = inputsOf(emptyList(), notActive, cursor)
            .plan(now + 24.hours.inWholeMilliseconds, NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST, unit = 1)
        assertEquals((notActive.drop(10) + notActive.take(10)).map { it.id }, later.window.map { it.id })
    }

    @Test
    fun `a window is made as large as the request units it is listed in hold`() {
        val now = 1_800_000_000_000L
        val random = Random(5)
        val silent = List(1_000) { giver(random) }.sortedBy { it.id }
        // A whole rotation read a quarter of an hour ago: 1,000 × 15 / 1,440 = 10.4, so 11 are due.
        val cursor = NativeFetchCursor(silent[99].id, now - 15.minutes.inWholeMilliseconds)
        val one = silentWindow(silent, cursor, now, NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST)
        assertEquals(11, one.due)
        assertEquals(silent.subList(100, 111).map { it.id }, one.window.map { it.id })
        // Listed 32 slots to a unit: 32 fit the one unit.
        val batched = silentWindow(silent, cursor, now, NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST, 32)
        assertEquals(32, batched.window.size)
        // Read them all: caught up to now, after the last.
        val after = assertNotNull(batched.cursorAfter(32, now, NATIVE_FETCH_SILENT_SPAN_MS))
        assertEquals(silent[131].id, after.last)
        assertEquals(now, after.at)
        // Read a part: caught up as far as they reach.
        val part = assertNotNull(one.cursorAfter(4, now, NATIVE_FETCH_SILENT_SPAN_MS))
        assertEquals(silent[103].id, part.last)
        assertEquals(cursor.at + 4 * NATIVE_FETCH_SILENT_SPAN_MS / 1_000, part.at)
        // Read none: it stands where it stood.
        assertNull(one.cursorAfter(0, now, NATIVE_FETCH_SILENT_SPAN_MS))
    }

    /**
     * Rounds every 10 to 20 minutes for four days over 600 silent givers, some ended early by
     * the relay, and the rotation's place kept between them as the account's state keeps it:
     * every giver is read within a span of the start, and again within a span and a round of
     * each time before. None waits longer, whatever the rounds that ended early read.
     */
    @Test
    fun `the silent window reads every silent giver within the span, round after round`() {
        val random = Random(6)
        val silent = List(600) { giver(random) }.sortedBy { it.id }
        val span = NATIVE_FETCH_SILENT_SPAN_MS
        val start = 1_800_000_000_000L
        val longestRound = 20.minutes.inWholeMilliseconds
        listOf(1, 32).forEach { unit ->
            var cursor: NativeFetchCursor? = null
            var now = start
            val lastRead = HashMap<Id, Long>()
            var longestGap = 0L
            while (now < start + 4 * span) {
                val plan = silentWindow(silent, cursor, now, span, NATIVE_FETCH_SILENT_MOST, unit)
                // One round in eight is ended by the relay part of the way.
                val read = if (random.nextInt(8) == 0) random.nextInt(plan.window.size + 1) else plan.window.size
                plan.window.take(read).forEach { giver ->
                    val before = lastRead[giver.id] ?: start
                    longestGap = maxOf(longestGap, now - before)
                    lastRead[giver.id] = now
                }
                cursor = plan.cursorAfter(read, now, span) ?: cursor
                now += random.nextLong(10.minutes.inWholeMilliseconds, longestRound + 1)
            }
            assertEquals(silent.size, lastRead.size, "unit $unit: a giver was never read")
            assertTrue(longestGap <= span + longestRound, "unit $unit: a giver waited ${longestGap / 60_000} minutes")
            silent.forEach { giver ->
                assertTrue(now - lastRead.getValue(giver.id) <= span + longestRound, "unit $unit: $giver starved")
            }
        }
    }

    // ------------------------------------------------------------------------ rounds

    /**
     * B holds the `deviceAdd` of A and C, active, and of 200 devices that A paired and removed
     * before B was paired: those are silent to B, which never met them and took each removal
     * with the `deviceAdd`. A round lists A and C first, then the window of the silent ones,
     * then, as all 200 are due and the relay's budget is not short, the rest; the round after,
     * in a new process, goes on from the last one read.
     */
    @Test
    fun `a round lists the active givers first, even with hundreds that are not, and the next goes on from the last`() {
        val cast = cast(removed = 200)
        val b = cast.b
        val listing = Listing(mail.mailbox)
        val first = runBlocking { fetchOf(b).round(b.accountId, listing, mail.ticket, mail.limits) }
        assertEquals(NativeFetchRound(), first)
        val slots = cast.slotsOf(b)
        val activeSlots = listOf(cast.a.device, cast.c.device).sorted().map(slots::getValue)
        val silentSlots = cast.removed.sorted().map(slots::getValue)
        assertEquals(activeSlots + silentSlots, listing.slots)
        assertEquals(cast.removed.sorted().last(), b.cursor()?.last)

        // A quarter of an hour later, in a new process: those due since, from the first again.
        listing.slots.clear()
        b.now += 15.minutes
        b.restart()
        val second = runBlocking { fetchOf(b).round(b.accountId, listing, mail.ticket, mail.limits) }
        assertEquals(NativeFetchRound(), second)
        assertEquals(activeSlots, listing.slots.take(2))
        val due = listing.slots.drop(2)
        assertTrue(due.isNotEmpty() && due.size < 10, "${due.size} slots listed")
        assertEquals(silentSlots.take(due.size), due)

        // With the relay's batches: the active givers in a batch of their own, first.
        listing.batches.clear()
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits())
        runBlocking { fetchOf(b).round(b.accountId, listing, mail.ticket, limits) }
        assertEquals(activeSlots, listing.batches.first())
        assertTrue(listing.batches.drop(1).flatten().none { it in activeSlots })
    }

    /**
     * The relay answers the tenth listing that this address is over its allowance: the round
     * ends there, after A and C, active, were read and A's item taken; the rotation stands at the
     * last silent giver read, and the next round starts its window at the one refused.
     */
    @Test
    fun `a relay over its allowance ends the round after the active givers, and the next goes on from there`() {
        val cast = cast(removed = 40)
        val (a, b) = cast.a to cast.b
        a.saved(NativeChange.NewItem(noteRow("For B")))
        mail.put(a, b, leftItems(a, b))
        val limited = Listing(
            ChangingQueue(mail.mailbox) { method, index ->
                RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, 60L)
                    .takeIf { method == "LIST" && index == 9 }
            },
        )
        val fetch = fetchOf(b)

        val first = runBlocking { fetch.round(b.accountId, limited, mail.ticket, mail.limits) }
        assertEquals(NativeFetchEnd.RetryLater, first.end)
        assertEquals(60L, first.retryAfterSeconds)
        // A, active, was read first: its item was taken, and deleted.
        assertEquals(1, first.taken)
        assertTrue(mail.slot(a, b).isEmpty())
        val slots = cast.slotsOf(b)
        val activeSlots = listOf(a.device, cast.c.device).sorted().map(slots::getValue)
        val silent = cast.removed.sorted()
        // Two active, then seven silent read; the eighth was refused.
        assertEquals(activeSlots + silent.take(8).map(slots::getValue), limited.slots)
        assertEquals(silent[6], b.cursor()?.last)

        val next = Listing(mail.mailbox)
        b.now += 1.minutes
        assertEquals(NativeFetchRound(), runBlocking { fetch.round(b.accountId, next, mail.ticket, mail.limits) })
        assertEquals(activeSlots, next.slots.take(2))
        assertEquals(slots.getValue(silent[7]), next.slots[2])
    }

    /**
     * The rounds of a fetch with a span of an hour and at most 8 silent givers a round, every 5
     * minutes for 3 hours, each in a process of its own: every one of 40 silent givers is read
     * within an hour and a round of the start, and of each time before.
     */
    @Test
    fun `every silent giver is read within the span, across processes`() {
        val cast = cast(removed = 40)
        val b = cast.b
        val names = cast.slotsOf(b).entries.associate { (giver, slot) -> slot to giver }
        val span = 1.hours.inWholeMilliseconds
        val round = 5.minutes.inWholeMilliseconds
        val start = b.now.toEpochMilliseconds()
        val lastRead = HashMap<Id, Long>()
        var longestGap = 0L
        repeat(36) {
            val listing = Listing(mail.mailbox)
            val fetch = fetchOf(b, spanMs = span, most = 8)
            runBlocking { fetch.round(b.accountId, listing, mail.ticket, mail.limits) }
            val now = b.now.toEpochMilliseconds()
            listing.slots.map(names::getValue).filter { it in cast.removed }.forEach { giver ->
                longestGap = maxOf(longestGap, now - (lastRead[giver] ?: start))
                lastRead[giver] = now
            }
            b.now += 5.minutes
        }
        assertEquals(cast.removed.toSet(), lastRead.keys)
        assertTrue(longestGap <= span + round, "a giver waited ${longestGap / 60_000} minutes")
    }

    // ------------------------------------------------------------------------ what a round reads under the lock

    @Test
    fun `the link check stops at the first other device and loads no statement`() {
        val aDriver = CountingDriver(openDriver())
        val a = firstDevice("A", driver = aDriver)
        val alone = a.locked { database -> hasLinkCandidate(database, a.accountId) }
        assertFalse(alone)
        assertFalse(a.locked { hasMailGiver(a.store().statements()) })

        val bDriver = CountingDriver(openDriver())
        val b = pairDevice(a, "B", driver = bDriver)
        closing += b
        val before = bDriver.statementLoads.get()
        assertTrue(b.locked { database -> hasLinkCandidate(database, b.accountId) })
        assertEquals(before, bDriver.statementLoads.get())
        assertTrue(a.locked { database -> hasLinkCandidate(database, a.accountId) })
        // The check of a loaded state, which the link's plan makes, says the same as the list.
        listOf(a, b).forEach { device ->
            val statements = device.locked { device.store().statements() }
            assertEquals(mailGivers(statements).isNotEmpty(), hasMailGiver(statements))
        }
    }

    @Test
    fun `the givers of a state are read once, and again once it changed`() {
        val driver = CountingDriver(openDriver())
        val a = firstDevice("A")
        val b = pairDevice(a, "B", driver = driver)
        closing += b
        settle(listOf(a, b))
        val fetch = fetchOf(b)
        val round = { runBlocking { fetch.round(b.accountId, mail.mailbox, mail.ticket, mail.limits) } }

        var loads = driver.statementLoads.get()
        round()
        assertEquals(1L, driver.statementLoads.get() - loads)
        loads = driver.statementLoads.get()
        round()
        round()
        assertEquals(0L, driver.statementLoads.get() - loads, "A round of the same state loaded the statements.")

        // B takes a new device's `deviceAdd`: its state moves on, and the new giver is read.
        val c = pairDevice(a, "C")
        closing += c
        settle(listOf(a, b))
        loads = driver.statementLoads.get()
        val listing = Listing(mail.mailbox)
        runBlocking { fetch.round(b.accountId, listing, mail.ticket, mail.limits) }
        assertEquals(1L, driver.statementLoads.get() - loads)
        assertTrue(slotFrom(b, c.device) in listing.slots)
    }

    // ------------------------------------------------------------------------ nothing missed

    /**
     * R, paired once B was, leaves B an item; then A removes R, and B takes the removal an hour
     * after it took R's `deviceAdd`. R is in the rotation of the givers that are not active: the
     * next round, the first of B, reads its slot, and takes the item.
     */
    @Test
    fun `an item a giver left before it was removed is taken, the giver removed lately`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val r = pairDevice(a, "R")
        closing += r
        settle(listOf(a, b))
        r.saved(NativeChange.NewItem(noteRow("From R")))
        val items = leftItems(r, b)
        assertTrue(items.isNotEmpty())
        mail.put(r, b, items)
        b.now += 1.hours
        assertIs<NativeHostAnswer.Signed>(
            runBlocking { a.removeDevice(r.device) },
        )
        settle(listOf(a, b))
        assertNull(b.locked { NativePeers(it, b.accountId).lastMet(r.device) })
        val plan = planOf(b)
        assertEquals(listOf(r.device), plan.window.map { it.id })

        val round = runBlocking {
            fetchOf(b).round(b.accountId, mail.mailbox, mail.ticket, mail.limits)
        }
        assertEquals(items.size, round.taken)
        assertTrue(mail.slot(r, b).isEmpty())
    }

    /**
     * B is away while A pairs R and R leaves B an item; A removes R; B takes R's `deviceAdd`
     * and its removal at once. R is silent to B: it is in the window of the next round, which
     * takes the item.
     */
    @Test
    fun `an item a giver left before it was removed is taken, the giver silent`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val r = pairDevice(a, "R")
        closing += r
        r.saved(NativeChange.NewItem(noteRow("From R")))
        val items = leftItems(r, b)
        assertTrue(items.isNotEmpty())
        mail.put(r, b, items)
        assertIs<NativeHostAnswer.Signed>(
            runBlocking { a.removeDevice(r.device) },
        )
        settle(listOf(a, b))
        val plan = planOf(b)
        assertEquals(listOf(r.device), plan.window.map { it.id })

        val round = runBlocking {
            fetchOf(b).round(b.accountId, mail.mailbox, mail.ticket, mail.limits)
        }
        assertEquals(items.size, round.taken)
        assertTrue(mail.slot(r, b).isEmpty())
    }

    @Test
    fun `an item of ends alone of a removed giver reaches the listener`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val r = pairDevice(a, "R")
        closing += r
        settle(listOf(a, b, r))
        r.saved(NativeChange.NewItem(noteRow("Ends")))
        val ends = assertNotNull(leaving(r, b).items.first().bundle.ends)
        assertFalse(ends.isEmpty)
        mail.put(r, b, listOf(makeItem(r, b, Bundle(ends = ends))))
        assertIs<NativeHostAnswer.Signed>(
            runBlocking { a.removeDevice(r.device) },
        )
        settle(listOf(a, b))
        val told = Collections.synchronizedList(mutableListOf<Pair<Id, Ends>>())
        val fetch = fetchOf(b, ends = { _, _, giver, shown, _, _ -> told += giver to shown })

        val round = runBlocking { fetch.round(b.accountId, mail.mailbox, mail.ticket, mail.limits) }
        assertEquals(1, round.taken)
        assertEquals(listOf(r.device to ends), told.toList())
    }

    // ------------------------------------------------------------------------ cut short, or failed

    /**
     * A round lists the silent givers 8 to a batch, and stops in the third batch, its session
     * ended. The two batches read are kept: the next round goes on after them.
     */
    @Test
    fun `a round cut short keeps the silent givers it read`() {
        val cast = cast(removed = 40)
        val b = cast.b
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits(slots = 8))
        val stalled = CompletableDeferred<Unit>()
        val lists = AtomicInteger()
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
                if (lists.getAndIncrement() == 3) {
                    stalled.complete(Unit)
                    awaitCancellation()
                }
                return mail.mailbox.listMany(refs)
            }
        }
        runBlocking(Dispatchers.Default) {
            val round = async { fetchOf(b).round(b.accountId, queue, mail.ticket, limits) }
            stalled.await()
            round.cancelAndJoin()
        }
        assertEquals(cast.removed.sorted()[15], b.cursor()?.last)
    }

    /**
     * The listing of the fourth giver of the window, not active, fails: the round goes on, and
     * reads the rest of its window, and the rotation moves past it. The next round lists the one
     * whose listing failed first, after the active givers; once listed, the round after does not.
     */
    @Test
    fun `a failed listing of a giver of the window is listed first next round, and the rotation goes on`() {
        val cast = cast(removed = 40)
        val b = cast.b
        // Two listings of the active givers, then the window's: the fourth of it fails.
        val failing = ChangingQueue(mail.mailbox) { method, index ->
            RelayQueueResult.Failed(RelayMailboxError.NETWORK).takeIf { method == "LIST" && index == 5 }
        }
        val round = runBlocking { fetchOf(b).round(b.accountId, failing, mail.ticket, mail.limits) }
        assertEquals(1, round.failed)
        val silent = cast.removed.sorted()
        assertEquals(silent.last(), b.cursor()?.last)
        val next = Listing(mail.mailbox)
        b.now += 1.minutes
        runBlocking { fetchOf(b).round(b.accountId, next, mail.ticket, mail.limits) }
        assertEquals(slotFrom(b, silent[3]), next.slots[2])
        val after = Listing(mail.mailbox)
        b.now += 1.minutes
        runBlocking { fetchOf(b).round(b.accountId, after, mail.ticket, mail.limits) }
        assertTrue(slotFrom(b, silent[3]) !in after.slots)
    }

    private fun SyncDevice.retryNext(ids: List<Id>) = locked { database ->
        database.nativeAccountStateQueries.updateFetchRetry(retry = encodeIds(ids), accountId = accountId)
    }

    @Test
    fun `overlapping retries keep the completed prefix when a later fetch is interrupted`() {
        val cast = cast(removed = 4)
        val b = cast.b
        val silent = cast.removed.sorted()
        val slots = cast.slotsOf(b)
        b.retryNext(silent.take(3))
        putJunk(slots.getValue(silent[2]), cast.a, b)
        // After the two active slots, the first retry fails again, the second succeeds
        // and the relay stops the round while reading the third.
        val limited = ChangingQueue(mail.mailbox) { method, index ->
            when {
                method == "LIST" && index == 2 -> RelayQueueResult.Failed(RelayMailboxError.NETWORK)
                method == "GET" -> RelayQueueResult.RetryLater(RelayMailboxError.RATE_LIMITED, 60L)
                else -> null
            }
        }
        val round = runBlocking { fetchOf(b).round(b.accountId, limited, mail.ticket, mail.limits) }
        assertEquals(NativeFetchEnd.RetryLater, round.end)
        assertEquals(listOf(silent[0], silent[2]), b.retry())
        assertEquals(silent[1], b.cursor()?.last)

        b.now += 1.minutes
        val next = Listing(mail.mailbox)
        runBlocking { fetchOf(b).round(b.accountId, next, mail.ticket, mail.limits) }
        assertEquals(listOf(silent[0], silent[2], silent[3]).map(slots::getValue), next.slots.drop(2))
        assertTrue(b.retry().isEmpty())
        // Two positions remained and another minute elapsed. The third position wraps to zero.
        assertEquals(silent[0], b.cursor()?.last)
    }

    @Test
    fun `overlapping retries derive each slot once and leave a gap where no name could be made`() {
        val cast = cast(removed = 3)
        val b = cast.b
        val silent = cast.removed.sorted()
        b.retryNext(silent.drop(1))
        val missing = b.sessionKeyOf(silent[1]).toByteArray().copyOf(32)
        val calls = AtomicInteger()
        val crypto = object : NativeAccountCrypto by testNativeCrypto {
            override fun x25519(
                secret: ByteArray,
                publicKey: ByteArray,
            ): ByteArray? {
                calls.incrementAndGet()
                return if (publicKey.contentEquals(missing)) null else testNativeCrypto.x25519(secret, publicKey)
            }
        }
        val fetch = NativeMailboxFetch(b.manager, Primitives(crypto), b.sessions, b.clock)
        val next = Listing(mail.mailbox)
        runBlocking { fetch.round(b.accountId, next, mail.ticket, mail.limits) }
        assertEquals(listOf(silent[2], silent[0]).map(cast.slotsOf(b)::getValue), next.slots.drop(2))
        assertEquals(silent[0], b.cursor()?.last)
        assertEquals(listOf(silent[1]), b.retry())
        assertEquals(2 + silent.size, calls.get())
    }

    /**
     * The listing of one of 40 givers that are not active always fails. Rounds every 5 minutes for
     * two hours, a span of an hour and a window of 8 givers, each round in a process of its own:
     * every other giver is read within an hour and a round of the start, and of each time before;
     * the one that fails is tried again in every round, first after the active givers, but where
     * the rotation reaches it.
     */
    @Test
    fun `a slot whose listing always fails holds no other back, and is tried again each round`() {
        val cast = cast(removed = 40)
        val b = cast.b
        val silent = cast.removed.sorted()
        val failing = slotFrom(b, silent[5])
        val names = cast.slotsOf(b).entries.associate { (giver, slot) -> slot to giver }
        val span = 1.hours.inWholeMilliseconds
        val round = 5.minutes.inWholeMilliseconds
        val start = b.now.toEpochMilliseconds()
        val lastRead = HashMap<Id, Long>()
        var longestGap = 0L
        val triedAt = mutableListOf<Int>()
        repeat(24) {
            val listing = Listing(
                object : RelayMailboxQueue by mail.mailbox {
                    override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> =
                        if (ref.slot == failing) {
                            RelayQueueResult.Failed(RelayMailboxError.NETWORK)
                        } else {
                            mail.mailbox.list(ref)
                        }
                },
            )
            runBlocking { fetchOf(b, spanMs = span, most = 8).round(b.accountId, listing, mail.ticket, mail.limits) }
            val now = b.now.toEpochMilliseconds()
            listing.slots.filter { it != failing }.map(names::getValue).filter { it in cast.removed }.forEach { giver ->
                longestGap = maxOf(longestGap, now - (lastRead[giver] ?: start))
                lastRead[giver] = now
            }
            triedAt += listing.slots.indexOf(failing)
            b.now += 5.minutes
        }
        assertEquals(cast.removed.toSet() - silent[5], lastRead.keys)
        assertTrue(longestGap <= span + round, "a giver waited ${longestGap / 60_000} minutes")
        // Tried again in every round after the first: first after the two active givers, but
        // where the rotation reached it again.
        assertTrue(triedAt.drop(1).none { it < 0 }, "$triedAt")
        assertTrue(triedAt.drop(1).count { it == 2 } >= 20, "$triedAt")
    }

    /**
     * A vault opened once a day reads the slot of each of 40 givers that are not active every
     * day, though a round's window holds 8 (made so here): past it, the round catches up while
     * the relay's budget allows.
     */
    @Test
    fun `a vault opened once a day reads every giver that is not active each day, past a round's window`() {
        val cast = cast(removed = 40)
        val b = cast.b
        val silentSlots = cast.removed.map { slotFrom(b, it) }.toSet()
        val days = (1..3).map {
            b.now += 24.hours
            val listing = Listing(mail.mailbox)
            runBlocking { fetchOf(b, most = 8).round(b.accountId, listing, mail.ticket, mail.limits) }
            listing.slots.count { it in silentSlots }
        }
        assertEquals(List(3) { 40 }, days)
    }

    /**
     * 384 givers that are not active, and a round once a day: each round's window of 128 and
     * what it catches up on read all 384, and the rotation is caught up to the round, with the
     * relay's batches or without.
     */
    @Test
    fun `with 384 givers that are not active and a round a day, each round reads them all`() {
        val random = Random(9)
        val silent = List(384) { giver(random) }.sortedBy { it.id }
        val span = NATIVE_FETCH_SILENT_SPAN_MS
        listOf(1, 32).forEach { unit ->
            var cursor: NativeFetchCursor? = null
            var now = 1_800_000_000_000L
            repeat(5) { day ->
                val plan = inputsOf(emptyList(), silent, cursor).plan(now, span, NATIVE_FETCH_SILENT_MOST, unit)
                val read = plan.window + plan.catchUp
                assertEquals(NATIVE_FETCH_SILENT_MOST, plan.window.size)
                assertEquals(silent.map { it.id }.toSet(), read.map { it.id }.toSet(), "unit $unit, day $day")
                val after = assertNotNull(plan.cursorAfter(read.size, now, span))
                assertEquals(now, after.at)
                cursor = after
                now += span
            }
        }
    }

    /**
     * 1,000 givers that are not active, a whole rotation due, and 128 that wait in the retries:
     * a round lists at most 512 of them in all, the retries among them, each once. Retries past
     * where the rotation reaches cut its catching up short; those it reaches count once.
     */
    @Test
    fun `a round lists at most 512 givers that are not active, its retries counted`() {
        val now = 1_800_000_000_000L
        val random = Random(10)
        val silent = List(1_000) { giver(random) }.sortedBy { it.id }
        listOf(silent.takeLast(NATIVE_FETCH_RETRY_MOST), silent.take(NATIVE_FETCH_RETRY_MOST)).forEach { retrying ->
            val retry = retrying.map { it.id }
            val plan = inputsOf(emptyList(), silent, retry = retry)
                .plan(now, NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST, unit = 1)
            assertEquals(retry, plan.retry.map { it.id })
            assertEquals(NATIVE_FETCH_SILENT_MOST, plan.window.size)
            val listed = (plan.retry + plan.window + plan.catchUp).map { it.id }.toSet()
            assertEquals(NATIVE_FETCH_SILENT_CATCH_UP, listed.size)
        }
    }

    /**
     * 128 givers that are not active wait in the retries, each in the tail of the round's
     * rotation, and the listing of the first giver of the first window always fails. The relay's
     * budget lets what a round must read go, waiting where it must; past the window, the round
     * catches up only while a listing goes at once, which it soon does not. Each round lists the
     * retries first, also those the rotation reaches, and no slot twice: they leave the retries
     * as they list, the failing one takes a place there, and the rotation moves on, round after
     * round.
     */
    @Test
    fun `a full set of retries in the rotation's tail is listed first, and the rotation goes on`() {
        val cast = cast(removed = 140)
        val b = cast.b
        val silent = cast.removed.sorted()
        val retrying = silent.takeLast(NATIVE_FETCH_RETRY_MOST)
        b.retryNext(retrying)
        val slots = cast.slotsOf(b)
        val failing = slots.getValue(silent[0])
        val time = AtomicLong()
        // What a round must read waits for the budget, on a clock that moves on at once; the
        // catching up gives way at its first wait.
        val budget = RelayQueueBudget(units = 11, reserve = 1, nowMs = time::get, sleep = { time.addAndGet(it) })
        val cursors = (1..3).map { round ->
            val listing = Listing(
                object : RelayMailboxQueue by mail.mailbox {
                    override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> =
                        if (ref.slot == failing) {
                            RelayQueueResult.Failed(RelayMailboxError.NETWORK)
                        } else {
                            mail.mailbox.list(ref)
                        }
                },
            )
            val queue = PacedRelayMailboxQueue(listing, budget)
            runBlocking { fetchOf(b, most = 8).round(b.accountId, queue, mail.ticket, mail.limits) }
            assertEquals(listing.slots.size, listing.slots.toSet().size, "Round $round listed a slot twice.")
            if (round == 1) {
                // The retries first, after the two active givers; once listed, they leave.
                assertEquals(retrying.map(slots::getValue), listing.slots.subList(2, 2 + retrying.size))
                assertEquals(listOf(silent[0]), b.retry())
            }
            b.now += 1.minutes
            assertNotNull(b.cursor(), "Round $round moved no rotation.")
        }
        assertEquals(3, cursors.map { it.last }.distinct().size, "$cursors")
        assertTrue(silent[0] in b.retry())
    }

    /**
     * 40 givers that are not active are due, a round's window holds 8 (made so here), and the
     * relay's budget has room for the active givers and the window alone: the round reads those,
     * catches up on none, and never waits for the budget. The rotation stands after the window.
     */
    @Test
    fun `a round catches up only while the relay's budget lets a listing go at once`() {
        val cast = cast(removed = 40)
        val b = cast.b
        // Active work may spend 11 units, background work 10: the two active givers and 8 more.
        val budget = RelayQueueBudget(
            units = 11,
            reserve = 1,
            nowMs = { 0L },
            sleep = { error("A listing waited for the budget.") },
        )
        val listing = Listing(mail.mailbox)
        val round = runBlocking {
            fetchOf(b, most = 8).round(b.accountId, PacedRelayMailboxQueue(listing, budget), mail.ticket, mail.limits)
        }
        assertEquals(NativeFetchEnd.Done, round.end)
        val silent = cast.removed.sorted()
        assertEquals(2 + 8, listing.slots.size)
        assertEquals(silent.take(8).map { slotFrom(b, it) }, listing.slots.drop(2))
        assertEquals(silent[7], b.cursor()?.last)
    }

    @Test
    fun `a yield while listing retries stops the scan even before the next poll is signalled`() {
        val cast = cast(removed = 4)
        val b = cast.b
        val silent = cast.removed.sorted()
        b.retryNext(silent.take(2))
        // Two active slots, then the first retry completes and the second gives way.
        val queue = ChangingQueue(mail.mailbox) { method, index ->
            if (method == "LIST" && index == 3) throw RelayQueueYielded()
            null
        }
        val listing = Listing(queue)
        val round = runBlocking { fetchOf(b, most = 3).round(b.accountId, listing, mail.ticket, mail.limits) }
        assertEquals(NativeFetchEnd.Done, round.end)
        assertEquals(silent.take(2).map { slotFrom(b, it) }, listing.slots.drop(2))
        assertEquals(silent.first(), b.cursor()?.last)
        assertEquals(listOf(silent[1]), b.retry())
    }

    @Test
    fun `a yield during a batch saves the completed prefix before flushing its deletes`() {
        val cast = cast(removed = 3)
        val b = cast.b
        val silent = cast.removed.sorted()
        val slots = silent.map { slotFrom(b, it) }
        slots.forEach { putJunk(it, cast.a, b) }
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits(slots = 8))
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun fetch(
                ref: RelayQueueRef,
                entry: String,
                maxBytes: Int,
            ): RelayQueueResult<RelayQueueItem> {
                if (ref.slot == slots[1]) throw RelayQueueYielded()
                return mail.mailbox.fetch(ref, entry, maxBytes)
            }

            override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
                assertEquals(silent.first(), b.cursor()?.last)
                return mail.mailbox.deleteMany(items)
            }
        }
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, limits) }
        assertEquals(NativeFetchEnd.Done, round.end)
        assertEquals(silent.first(), b.cursor()?.last)
        assertEquals(listOf(0, 2, 2), slots.map { mail.mailbox.queueItems(it).size })
    }

    /**
     * Six givers that are not active each left B two items, and one batch lists the six. The
     * relay's budget has room for the listings and the first slot's fetches alone (made so
     * here); the next fetch waits for it, and as it waits, the account's next round comes due.
     * The fetch gives way: the round ends at once, the deletes that wait for a batch give way
     * too, and the rotation stands after the first slot. The next round, of a fetch made anew as
     * after a restart, reads the five others first, then the first again, whose items it fetches
     * again and deletes.
     */
    @Test
    fun `a background fetch that waits gives way to the next round, the rotation before the slot`() {
        val cast = cast(removed = 6)
        val b = cast.b
        val silent = cast.removed.sorted()
        val slots = cast.slotsOf(b)
        silent.forEach { giver -> putJunk(slots.getValue(giver), cast.a, b) }
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits(slots = 8))
        // Active work may spend 5 units, background work 4: the two listings and two fetches.
        val round = givingWayRound(b, fetchOf(b), mail.mailbox, units = 5, limits)
        assertEquals(NativeFetchEnd.Done, round.end)
        assertEquals(silent.first(), b.cursor()?.last)
        // The first slot was read, its deletes dropped; the others were not read.
        assertEquals(List(silent.size) { 2 }, silent.map { mail.mailbox.queueItems(slots.getValue(it)).size })
        val listing = Listing(mail.mailbox)
        b.now += 1.minutes
        runBlocking { fetchOf(b).round(b.accountId, listing, mail.ticket, limits) }
        assertEquals((silent.drop(1) + silent.first()).map(slots::getValue), listing.batches[1])
        assertTrue(silent.all { mail.mailbox.queueItems(slots.getValue(it)).isEmpty() })
    }

    /**
     * As above, with room in the relay's budget: the account's next round comes due as the first
     * slot of the listing is read. The round reads no other slot of that listing; the rotation
     * stands after the first, whose items are deleted.
     */
    @Test
    fun `once the next round is due, no other slot of a background listing is read`() {
        val cast = cast(removed = 6)
        val b = cast.b
        val silent = cast.removed.sorted()
        val slots = cast.slotsOf(b)
        silent.forEach { giver -> putJunk(slots.getValue(giver), cast.a, b) }
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits(slots = 8))
        val nextDue = MutableStateFlow(false)
        val first = slots.getValue(silent.first())
        val fetched = Collections.synchronizedList(mutableListOf<String>())
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun fetch(
                ref: RelayQueueRef,
                entry: String,
                maxBytes: Int,
            ): RelayQueueResult<RelayQueueItem> {
                fetched += ref.slot
                if (ref.slot == first) nextDue.value = true
                return mail.mailbox.fetch(ref, entry, maxBytes)
            }
        }
        runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, limits, nextDue) }
        assertEquals(setOf(first), fetched.toSet())
        assertEquals(silent.first(), b.cursor()?.last)
        val left = silent.map { mail.mailbox.queueItems(slots.getValue(it)).size }
        assertEquals(listOf(0) + List(silent.size - 1) { 2 }, left)
    }

    /**
     * R left four items before being removed. After listing slots each round has budget for two
     * more requests, then must yield. A round reports the items it took before yielding. The next
     * round retries pending deletes and resumes at the first unread item. Each item is fetched
     * once, in order, and the slot eventually empties.
     */
    @Test
    fun `a slot read in part goes on from the first item not taken, round after round`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val r = pairDevice(a, "R")
        closing += b
        closing += r
        settle(listOf(a, b, r))
        val ends = r.locked { endsToward(r.store(), b.device) }
        mail.put(r, b, List(4) { makeItem(r, b, Bundle(ends = ends)) })
        val entries = mail.slot(r, b).map { it.entry }
        assertEquals(4, entries.toSet().size)
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(r.device) })
        settle(listOf(a, b))
        val told = Collections.synchronizedList(mutableListOf<Id>())
        val fetch = fetchOf(b, ends = { _, _, giver, _, _, _ -> told += giver })
        val fetched = Collections.synchronizedList(mutableListOf<String>())
        val counting = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun fetch(
                ref: RelayQueueRef,
                entry: String,
                maxBytes: Int,
            ): RelayQueueResult<RelayQueueItem> {
                fetched += entry
                return mail.mailbox.fetch(ref, entry, maxBytes)
            }
        }
        val rounds = mutableListOf<List<String>>()
        while (mail.slot(r, b).isNotEmpty() && rounds.size < ROUNDS) {
            val before = fetched.size
            givingWayRound(b, fetch, counting, units = 5)
            rounds += fetched.drop(before)
        }
        assertEquals(entries.take(2), rounds.first())
        assertEquals(entries, fetched.toList())
        assertEquals(List(2) { r.device }, told.toList())
        assertTrue(mail.slot(r, b).isEmpty())
    }

    /**
     * R, removed, left B an item of its ends with a statement of a later format, which waits, and
     * then an item another device made, which does not open. The relay's budget lets the round
     * list the slots and fetch the first item (made so here); the second fetch gives way. What R
     * showed in the item that waits is told before the round gives way. The next round does not
     * fetch that item again, which stays on the relay, and deletes the other.
     */
    @Test
    fun `what an item that waits showed is told before the round gives way`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val r = pairDevice(a, "R")
        closing += b
        closing += r
        settle(listOf(a, b, r))
        val ends = r.locked { endsToward(r.store(), b.device) }
        val later = laterFormatObject(size = 64, seed = 3)
        val waits = makeItem(r, b, Bundle(statements = listOf(later), ends = ends))
        mail.put(r, b, listOf(waits, makeItem(a, b, Bundle())))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(r.device) })
        settle(listOf(a, b))
        val told = Collections.synchronizedList(mutableListOf<Pair<Id, Ends>>())
        val fetch = fetchOf(b, ends = { _, _, giver, shown, _, _ -> told += giver to shown })
        // Active work may spend 4 units, background work 3: the two listings and a fetch.
        val first = givingWayRound(b, fetch, mail.mailbox, units = 4)
        assertEquals(1, first.left)
        assertEquals(listOf(r.device), told.map { it.first })
        assertFalse(told.single().second.isEmpty)
        val second = runBlocking { fetch.round(b.accountId, mail.mailbox, mail.ticket, mail.limits) }
        assertEquals(1, second.deleted)
        assertEquals(1, told.size)
        assertEquals(1, mail.slot(r, b).size)
    }

    /**
     * R left B an item of its ends with a statement of a later format, which waits, and then four
     * items another device made, which do not open. The fetch of the last starts only once the
     * first is taken, the others fetched ahead; there the round is cancelled, as a change of
     * connection cancels one, before what R showed is stored. The next round fetches the item that
     * waits again, and tells what R showed; the one after does not fetch it. It stays on the relay.
     */
    @Test
    fun `an item that waits, its round cancelled before what it showed is stored, is fetched again`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val r = pairDevice(a, "R")
        closing += b
        closing += r
        settle(listOf(a, b, r))
        val ends = r.locked { endsToward(r.store(), b.device) }
        val later = laterFormatObject(size = 64, seed = 3)
        val waits = makeItem(r, b, Bundle(statements = listOf(later), ends = ends))
        mail.put(r, b, listOf(waits) + List(NATIVE_FETCH_AHEAD) { makeItem(a, b, Bundle()) })
        val entries = mail.slot(r, b).map { it.entry }
        val told = Collections.synchronizedList(mutableListOf<Pair<Id, Ends>>())
        val fetch = fetchOf(b, ends = { _, _, giver, shown, _, _ -> told += giver to shown })
        val fetched = Collections.synchronizedList(mutableListOf<String>())
        val stopping = AtomicReference<Job?>()
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun fetch(
                ref: RelayQueueRef,
                entry: String,
                maxBytes: Int,
            ): RelayQueueResult<RelayQueueItem> {
                fetched += entry
                if (entry == entries.last()) {
                    stopping.getAndSet(null)?.let { round ->
                        round.cancel()
                        awaitCancellation()
                    }
                }
                return mail.mailbox.fetch(ref, entry, maxBytes)
            }
        }
        val first = runBlocking {
            val round = launch(start = CoroutineStart.LAZY) {
                fetch.round(b.accountId, queue, mail.ticket, mail.limits)
            }
            stopping.set(round)
            round.join()
            round
        }
        assertTrue(first.isCancelled)
        assertEquals(entries, fetched.toList())
        assertEquals(emptyList(), told.toList())
        fetched.clear()
        runBlocking { fetch.round(b.accountId, queue, mail.ticket, mail.limits) }
        assertEquals(entries, fetched.toList())
        assertEquals(listOf(r.device), told.map { it.first })
        assertFalse(told.single().second.isEmpty)
        assertEquals(entries.take(1), mail.slot(r, b).map { it.entry })
        fetched.clear()
        runBlocking { fetch.round(b.accountId, queue, mail.ticket, mail.limits) }
        assertEquals(emptyList(), fetched.toList())
        assertEquals(1, told.size)
    }

    /**
     * As the case before, but R is a guest's device, and its item holds the guest's new
     * `deviceAdd` beside its ends: the host's device H has taken in all it takes of the guest's
     * statements that day, so the intake puts it off, and the item stays on the relay until
     * another day. The round is cancelled before what R showed is stored: the next round fetches
     * the item again, and tells it; the one after does not fetch it that day.
     */
    @Test
    fun `an item put off, its round cancelled before what it showed is stored, is fetched again`() {
        val h = shareableHost("H")
        val r = inviteGuest(h, "R")
        val x = pairDevice(h, "X")
        closing += h
        closing += r
        closing += x
        settle(listOf(h, r, x))
        val added = addDevice(r)
        val guest = checkNotNull(r.locked { r.store().statements().statements[added]?.by })
        h.intakeLimits = IntakeLimits(statements = SPENT_SHARE)
        h.restart()
        h.useUp(guest, IntakeKind.Statements, SPENT_SHARE)
        val ends = r.locked { endsToward(r.store(), h.device) }
        val bytes = r.locked { PublicBytes(checkNotNull(r.store().statementBytes(added))) }
        val putOff = makeItem(r, h, Bundle(statements = listOf(bytes), ends = ends))
        mail.put(r, h, listOf(putOff) + List(NATIVE_FETCH_AHEAD) { makeItem(x, h, Bundle()) })
        val entries = mail.slot(r, h).map { it.entry }
        val told = Collections.synchronizedList(mutableListOf<Pair<Id, Ends>>())
        val fetch = fetchOf(h, ends = { _, _, giver, shown, _, _ -> told += giver to shown })
        val fetched = Collections.synchronizedList(mutableListOf<String>())
        val stopping = AtomicReference<Job?>()
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun fetch(
                ref: RelayQueueRef,
                entry: String,
                maxBytes: Int,
            ): RelayQueueResult<RelayQueueItem> {
                fetched += entry
                if (entry == entries.last()) {
                    stopping.getAndSet(null)?.let { round ->
                        round.cancel()
                        awaitCancellation()
                    }
                }
                return mail.mailbox.fetch(ref, entry, maxBytes)
            }
        }
        val first = runBlocking {
            val round = launch(start = CoroutineStart.LAZY) {
                fetch.round(h.accountId, queue, mail.ticket, mail.limits)
            }
            stopping.set(round)
            round.join()
            round
        }
        assertTrue(first.isCancelled)
        assertEquals(entries, fetched.toList())
        assertEquals(emptyList(), told.toList())
        assertTrue(added !in h.locked { h.store().statements().statements.keys })
        fetched.clear()
        runBlocking { fetch.round(h.accountId, queue, mail.ticket, mail.limits) }
        assertEquals(entries, fetched.toList())
        assertEquals(listOf(r.device), told.map { it.first })
        assertFalse(told.single().second.isEmpty)
        assertEquals(entries.take(1), mail.slot(r, h).map { it.entry })
        fetched.clear()
        runBlocking { fetch.round(h.accountId, queue, mail.ticket, mail.limits) }
        assertEquals(emptyList(), fetched.toList())
        assertEquals(1, told.size)
    }

    /**
     * B was removed, and A took it. A's vault is opened once a day, a week long, at the same
     * hour: each day's round reads B's slot, by the daily rotation of the givers that are not
     * active, whatever the day.
     */
    @Test
    fun `a removed giver's slot is read once a day, a vault opened once a day`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        closing += b
        settle(listOf(a, b))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device) })
        val listing = Listing(mail.mailbox)
        val slot = slotFrom(a, b.device)
        val read = (1..7).map {
            a.now += 24.hours
            val before = listing.slots.count { it == slot }
            runBlocking { fetchOf(a).round(a.accountId, listing, mail.ticket, mail.limits) }
            listing.slots.count { it == slot } > before
        }
        assertEquals(List(7) { true }, read)
    }

    /**
     * The listing of A's slot, active, fails; the round goes on, and reads every silent giver of
     * its window: the rotation moves on past them all.
     */
    @Test
    fun `a listing of an active giver that failed does not hold the silent rotation`() {
        val cast = cast(removed = 40)
        val b = cast.b
        val failing = ChangingQueue(mail.mailbox) { method, index ->
            RelayQueueResult.Failed(RelayMailboxError.NETWORK).takeIf { method == "LIST" && index == 0 }
        }
        val round = runBlocking { fetchOf(b).round(b.accountId, failing, mail.ticket, mail.limits) }
        assertEquals(1, round.failed)
        assertEquals(cast.removed.sorted().last(), b.cursor()?.last)
    }

    /**
     * With the relay's batches, an item of A, active, waits for its delete as the round reads R's
     * slot, of a giver removed lately; R's item fills the batch, which goes then. It holds an
     * active giver's delete: it goes as active work.
     */
    @Test
    fun `the deletes of an active giver's items go as active work, whenever they go`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val r = pairDevice(a, "R")
        closing += r
        settle(listOf(a, b))
        r.saved(NativeChange.NewItem(noteRow("From R")))
        mail.put(r, b, leftItems(r, b))
        b.now += 1.hours
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(r.device) })
        settle(listOf(a, b))
        a.saved(NativeChange.NewItem(noteRow("From A")))
        val fromA = leftItems(a, b)
        mail.put(a, b, fromA)
        val priorities = Collections.synchronizedList(mutableListOf<RelayQueuePriority?>())
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun deleteMany(items: List<Pair<RelayQueueRef, String>>): RelayQueueResult<Set<Int>> {
                priorities += currentCoroutineContext()[RelayQueuePriority]
                return mail.mailbox.deleteMany(items)
            }
        }
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits(items = fromA.size + 1))
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, limits) }
        assertTrue(round.taken > fromA.size)
        assertEquals(RelayQueuePriority.Active, priorities.first())
    }

    /**
     * The relay takes the batch list of the active givers, then refuses the next: the rest of the
     * round lists one slot at a time. One listing fails, and the slot after it is still read.
     */
    @Test
    fun `once the relay refuses a batch list, the rest of the round lists a slot at a time`() {
        val cast = cast(removed = 6)
        val b = cast.b
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits(slots = 2))
        val manies = AtomicInteger()
        val singles = AtomicInteger()
        val listed = Collections.synchronizedList(mutableListOf<String>())
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> =
                if (manies.getAndIncrement() == 0) mail.mailbox.listMany(refs) else RelayQueueResult.Unsupported

            override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
                listed += ref.slot
                return if (singles.getAndIncrement() == 2) {
                    RelayQueueResult.Failed(RelayMailboxError.NETWORK)
                } else {
                    mail.mailbox.list(ref)
                }
            }
        }
        runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, limits) }
        val silent = cast.removed.sorted().map { slotFrom(b, it) }
        assertEquals(silent, listed.toList())
    }

    /**
     * The relay says it lists slots in batches, and refuses the first batch list: the slots of A
     * and C, both active, each of which left B an item. The group is listed again one slot at a
     * time, and the listing of the first fails: the second is still read, and its item taken.
     */
    @Test
    fun `a refused batch list is listed again a slot at a time, and a failed one costs its slot alone`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        closing += b
        closing += c
        settle(listOf(a, b, c))
        val (first, second) = listOf(a, c).sortedBy { it.device }
        listOf(first, second).forEach { giver -> mail.put(giver, b, listOf(makeItem(giver, b, Bundle()))) }
        val failed = slotFrom(b, first.device)
        val manies = AtomicInteger()
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
                manies.incrementAndGet()
                return RelayQueueResult.Unsupported
            }

            override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> =
                if (ref.slot == failed) RelayQueueResult.Failed(RelayMailboxError.NETWORK) else mail.mailbox.list(ref)
        }
        val limits = mail.limits.copy(batch = RelayMailboxQueueBatchLimits(slots = 2))
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, limits) }
        assertEquals(1, manies.get())
        assertEquals(1, round.failed)
        assertEquals(1, round.taken)
        assertTrue(mail.slot(second, b).isEmpty())
        assertEquals(1, mail.slot(first, b).size)
    }

    /**
     * A removed B, and so did C, synced with A. The first of B's active givers by id left B its
     * removal; the other left it an item too. B's round takes the removal from the first slot,
     * and stops: every request after the fetch of that item goes as background work, the second
     * giver's slot and the deletes too.
     */
    @Test
    fun `once an item stops this device, the rest of its round goes as background work`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        closing += b
        closing += c
        settle(listOf(a, b, c))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device) })
        settle(listOf(a, c))
        val (first, second) = listOf(a, c).sortedBy { it.device }
        val removal = leftItems(first, b)
        assertEquals(1, removal.size)
        mail.put(first, b, removal)
        mail.put(second, b, listOf(makeItem(second, b, Bundle())))
        val requests = Collections.synchronizedList(mutableListOf<Pair<String, RelayQueuePriority?>>())
        suspend fun record(method: String) {
            requests += method to currentCoroutineContext()[RelayQueuePriority]
        }
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
                record("LIST")
                return mail.mailbox.list(ref)
            }

            override suspend fun fetch(
                ref: RelayQueueRef,
                entry: String,
                maxBytes: Int,
            ): RelayQueueResult<RelayQueueItem> {
                record("GET")
                return mail.mailbox.fetch(ref, entry, maxBytes)
            }

            override suspend fun delete(
                ref: RelayQueueRef,
                entry: String,
            ): RelayQueueResult<Unit> {
                record("DELETE")
                return mail.mailbox.delete(ref, entry)
            }
        }
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, mail.limits) }
        assertTrue(b.locked { b.store().isStopped() })
        assertEquals(1, round.taken)
        assertEquals(1, round.deleted)
        val all = requests.toList()
        // The listing and the fetch of the first slot: active work.
        assertEquals(listOf("LIST", "GET"), all.take(2).map { it.first })
        assertEquals(listOf(RelayQueuePriority.Active, RelayQueuePriority.Active), all.take(2).map { it.second })
        // The rest: the first slot's delete, then the second slot's listing, fetch and delete.
        assertEquals(listOf("DELETE", "LIST", "GET", "DELETE"), all.drop(2).map { it.first })
        assertEquals(setOf(RelayQueuePriority.Background), all.drop(2).map { it.second }.toSet())
    }

    /**
     * A removed B, which B did not hear of yet: A left B its removal, then three items more. The
     * relay's budget holds two requests (made so here): the listing of A's slot and the fetch of
     * the removal take them, and the fetches ahead of the three wait for it, asked as active
     * work. B takes its removal and stops: the fetches that wait go as background work, and
     * nothing after the stop takes from what the budget keeps for active work.
     */
    @Test
    fun `once an item stops this device, the fetches ahead that wait go as background work`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        closing += b
        settle(listOf(a, b))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device) })
        val removal = leftItems(a, b)
        assertEquals(1, removal.size)
        mail.put(a, b, removal + List(3) { index -> byteArrayOf(index.toByte(), 1, 2, 3) })
        val now = AtomicLong()
        val released = CompletableDeferred<Unit>()
        val budget = RelayQueueBudget(
            units = 2,
            reserve = 1,
            nowMs = now::get,
            sleep = { ms ->
                // Background work waits once the stop is over: what waited before may go on then.
                if (currentCoroutineContext()[RelayQueuePriority] == RelayQueuePriority.Background) {
                    released.complete(Unit)
                }
                withTimeoutOrNull(RELEASE_MS) { released.await() }
                now.addAndGet(ms)
            },
        )
        val takes = Collections.synchronizedList(mutableListOf<Pair<RelayQueuePriority, Long>>())
        budget.onTaken = { _, _, priority, waitedMs -> takes += priority to waitedMs }
        val queue = PacedRelayMailboxQueue(mail.mailbox, budget)
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, mail.limits) }
        assertTrue(b.locked { b.store().isStopped() })
        assertEquals(1, round.taken)
        val all = takes.toList()
        // The listing and the fetch of the removal, before the stop: active work, at once.
        assertEquals(List(2) { RelayQueuePriority.Active to 0L }, all.take(2))
        // Everything after: background work, the fetches of the three items among it.
        val after = all.drop(2)
        assertTrue(after.size >= 3, "$all")
        assertEquals(setOf(RelayQueuePriority.Background), after.map { it.first }.toSet())
    }

    /**
     * B was removed and took it: it has stopped. A round of B's deletes what is left for it
     * unread, at the relay budget's background priority, A's slot too.
     */
    @Test
    fun `a device that stopped fetches as background work`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(b.device) })
        NativeLeaveRunner(a, mail).use { assertTrue(it.leaveDue()) }
        runBlocking { fetchOf(b).round(b.accountId, mail.mailbox, mail.ticket, mail.limits) }
        assertTrue(b.locked { b.store().isStopped() })
        mail.put(a, b, listOf(byteArrayOf(1, 2, 3)))
        val priorities = Collections.synchronizedList(mutableListOf<RelayQueuePriority?>())
        val queue = object : RelayMailboxQueue by mail.mailbox {
            override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
                priorities += currentCoroutineContext()[RelayQueuePriority]
                return mail.mailbox.list(ref)
            }
        }
        val round = runBlocking { fetchOf(b).round(b.accountId, queue, mail.ticket, mail.limits) }
        assertEquals(1, round.deleted)
        assertTrue(priorities.isNotEmpty())
        assertEquals(setOf(RelayQueuePriority.Background), priorities.toSet())
    }

    // ------------------------------------------------------------------------ support

    /** A, C, and B, which A paired once it had paired and removed [removed] devices. */
    private class Cast(
        val a: SyncDevice,
        val b: SyncDevice,
        val c: SyncDevice,
        val removed: List<Id>,
    ) {
        /** The name of the slot of each giver of [receiver], as the receiver works it out. */
        fun slotsOf(receiver: SyncDevice): Map<Id, String> =
            (listOf(a.device, c.device) + removed).associateWith { slotFrom(receiver, it) }
    }

    private fun cast(removed: Int): Cast {
        val a = firstDevice("A")
        val c = pairDevice(a, "C")
        closing += c
        val gone = List(removed) { addDevice(a) }
        gone.forEach { device ->
            assertIs<NativeHostAnswer.Signed>(runBlocking { a.removeDevice(device, checked = false) })
        }
        a.checkAgainstRebuild()
        val b = pairDevice(a, "B")
        closing += b
        return Cast(a, b, c, gone)
    }

    private fun fetchOf(
        device: SyncDevice,
        ends: NativeItemEndsListener = NativeItemEndsListener.None,
        spanMs: Long = NATIVE_FETCH_SILENT_SPAN_MS,
        most: Int = NATIVE_FETCH_SILENT_MOST,
    ) = NativeMailboxFetch(
        db = device.manager,
        primitives = device.primitives,
        sessions = device.sessions,
        clock = device.clock,
        ends = ends,
        silentSpanMs = spanMs,
        silentMost = most,
    )

    /**
     * One round of [device] by [fetch] on [queue], paced by a budget of [units] a minute, one of
     * them kept for active work, whose minute never ends: a take that waits for it makes the
     * account's next round due, and gives way.
     */
    private fun givingWayRound(
        device: SyncDevice,
        fetch: NativeMailboxFetch,
        queue: RelayMailboxQueue,
        units: Int,
        limits: RelayMailboxQueueLimits = mail.limits,
    ): NativeFetchRound {
        val nextDue = MutableStateFlow(false)
        val budget = RelayQueueBudget(
            units = units,
            reserve = 1,
            nowMs = { 0L },
            sleep = {
                nextDue.value = true
                awaitCancellation()
            },
        )
        return runBlocking {
            withTimeout(ROUND_MS) {
                fetch.round(device.accountId, PacedRelayMailboxQueue(queue, budget), mail.ticket, limits, nextDue)
            }
        }
    }

    /** What the next round of [device] reads, by the fetch's own planning. */
    private fun planOf(device: SyncDevice): NativeFetchPlan {
        val now = device.now.toEpochMilliseconds()
        val inputs = assertNotNull(
            device.locked { database ->
                database.transactionWithResult<NativeFetchInputs?> {
                    readFetchInputs(database, device.accountId, device.primitives)
                }
            },
        )
        return inputs.plan(now, NATIVE_FETCH_SILENT_SPAN_MS, NATIVE_FETCH_SILENT_MOST, unit = 1)
    }

    /**
     * Two items in [slot], of a giver that is not active toward [receiver], that [other] made for
     * [receiver]: they do not open as that giver's, and a round fetches each and deletes it.
     */
    private fun putJunk(
        slot: String,
        other: SyncDevice,
        receiver: SyncDevice,
    ) = runBlocking {
        val ref = RelayQueueRef(mail.ticket, slot)
        repeat(2) { assertIs<RelayQueueResult.Done<*>>(mail.mailbox.add(ref, makeItem(other, receiver, Bundle()))) }
    }

    private fun SyncDevice.cursor(): NativeFetchCursor? = locked { database ->
        database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOne()
            .let { row -> row.fetchCursor?.let { NativeFetchCursor(Id.of(it), checkNotNull(row.fetchCursorAt)) } }
    }

    /** The givers that are not active whose listing failed, as the account's state keeps them. */
    private fun SyncDevice.retry(): List<Id> = locked { database ->
        val row = database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOne()
        row.fetchRetry?.let(::decodeIds).orEmpty()
    }

    /** TEST ONLY: the queue slots of [inner], with the slots of each listing kept in order. */
    private class Listing(private val inner: RelayMailboxQueue) : RelayMailboxQueue by inner {
        /** Each slot listed, in order. */
        val slots: MutableList<String> = Collections.synchronizedList(mutableListOf())

        /** The slots of each batch list, in order. */
        val batches: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())

        override suspend fun list(ref: RelayQueueRef): RelayQueueResult<List<RelayQueueEntry>> {
            slots += ref.slot
            return inner.list(ref)
        }

        override suspend fun listMany(refs: List<RelayQueueRef>): RelayQueueResult<List<List<RelayQueueEntry>>> {
            batches += refs.map { it.slot }
            slots += refs.map { it.slot }
            return inner.listMany(refs)
        }
    }

    private companion object {
        /** How long, in real time, a take that waited before the stop waits at most for it. */
        const val RELEASE_MS = 2_000L

        /** How long, in real time, a round that gives way takes at most. */
        const val ROUND_MS = 10_000L

        /** The rounds a test of a slot read in part runs at most. */
        const val ROUNDS = 8

        /** What a guest's statements a device takes in a day, all used up beforehand: no more is taken. */
        const val SPENT_SHARE = 4_000L

        /** A giver of a session key of its own, of no device: the plan reads only its id. */
        fun giver(random: Random) = NativeFetchGiver(Id.of(random.nextBytes(32)), PublicBytes(ByteArray(1)))

        fun inputsOf(
            active: List<NativeFetchGiver>,
            notActive: List<NativeFetchGiver>,
            cursor: NativeFetchCursor? = null,
            retry: List<Id> = emptyList(),
        ): NativeFetchInputs {
            val me = Id.of(ByteArray(32) { 1 })
            val givers = NativeFetchGivers(
                stateNumber = 0L,
                account = me,
                me = me,
                active = active.sortedBy { it.id },
                notActive = notActive.sortedBy { it.id },
            )
            return NativeFetchInputs("", me, me, givers, cursor, retry)
        }
    }
}

/** TEST ONLY: the name of the slot of what [giver] leaves [receiver], as the receiver works it out. */
internal fun slotFrom(
    receiver: SyncDevice,
    giver: Id,
): String {
    val secret = Base64.decode((receiver.token.deviceKeys as NativeAccountToken.DeviceKeys.InVault).sessionSecret)
    val keys = SealingKeys.of(receiver.primitives, secret)
    try {
        val names = checkNotNull(
            RelayNames.of(
                receiver.primitives,
                keys,
                receiver.sessionKeyOf(giver),
                receiver.acct,
                receiver.device,
                giver,
            ),
        )
        names.signalKey.fill(0)
        return names.fromPeer.toByteArray().toHexString()
    } finally {
        keys.wipe()
        secret.fill(0)
    }
}
