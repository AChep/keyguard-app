package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.ENTRIES_PER_DAY
import com.artemchep.keyguard.feature.nativeaccount.give.HOST_STATEMENTS_PER_DAY
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.give.STATEMENTS_PER_DAY
import com.artemchep.keyguard.feature.nativeaccount.give.leaveItems
import com.artemchep.keyguard.feature.nativeaccount.give.owedByEnds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchRound
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeHanding
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeIntakeStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.StoreBytes
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.intakeDay
import com.artemchep.keyguard.provider.nativeaccount.sync.link
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/**
 * The intake on the cast: per day and per person a device
 * takes in a bounded amount, and more waits with the sender. The limits are small and each
 * device's clock is the test's: a day goes by when a test moves it. After every arrival each
 * device's rows equal a rebuild of its facts (`SyncDevice`'s check).
 */
@Suppress("TooManyFunctions") // One test for each way the intake shows.
class NativeIntakeSyncTest {
    @Test
    fun `a guest's share runs out, the rest waits with the sender, the others' come, and the next day it goes on`() {
        val cast = cast()
        settleRecorded(cast.devices)
        // H2 takes in little of each person in a day; a day it has taken nothing of anyone yet.
        cast.h2.intakeLimits = IntakeLimits(entries = SMALL_SHARE)
        cast.h2.restart()
        cast.h2.now += 1.days
        val anns = (1..ANN_ITEMS).map { noteRow("From Ann $it", notes = "Ann's note $it") }
        anns.forEach { cast.a1.saved(NativeChange.NewItem(it, cast.family.toString())) }
        val cys = noteRow("From Cy")
        cast.c1.saved(NativeChange.NewItem(cys, cast.work.toString()))
        val hosts = noteRow("From the host")
        cast.h1.saved(NativeChange.NewItem(hosts, cast.family.toString()))
        settleRecorded(listOf(cast.h1, cast.a1, cast.c1))
        // One session between the host's two devices.
        session(cast.h1, cast.h2)
        assertNotNull(cast.h2.cipher(cys.cipherId), "Cy's entry did not arrive.")
        assertNotNull(cast.h2.cipher(hosts.cipherId), "The host's entry did not arrive.")
        val missing = anns.filter { cast.h2.cipher(it.cipherId) == null }
        assertTrue(missing.isNotEmpty(), "Ann's share did not run out.")
        assertTrue(missing.size < anns.size, "None of Ann's entries came.")
        assertTrue(cast.h2.intakeOf(cast.ann, IntakeKind.Entries) <= SMALL_SHARE)
        // Nothing that was put off is in any table, the inbox included.
        val family = cast.h1.factsOf(cast.family)
        val putOff = family.entries - cast.h2.entriesOf(family.auths)
        assertTrue(putOff.isNotEmpty())
        cast.h2.assertHoldsNoneOf(putOff, family.payloads - cast.h2.payloadsHeld())
        // The next day it goes on.
        cast.h2.now += 1.days
        session(cast.h1, cast.h2)
        anns.forEach { assertNotNull(cast.h2.cipher(it.cipherId), "Ann's entry did not come the next day.") }
    }

    @Test
    fun `a mailbox item with something put off stays on the relay, not fetched again that day, taken another`() {
        val mail = TestMail()
        val cast = cast()
        settleRecorded(cast.devices)
        val anns = (1..ANN_ITEMS).map { noteRow("Left by Ann $it", notes = "Ann's note $it") }
        anns.forEach { cast.a1.saved(NativeChange.NewItem(it, cast.family.toString())) }
        // Each item stands alone: with its entry, and the deviceAdd beside it, which H2 holds and
        // which counts for nobody. Room for a little more than half of the entries in a day.
        val weighed = oneItemEach(cast.a1, cast.h2)
        val items = weighed.map { it.first }
        assertEquals(ANN_ITEMS, items.size)
        cast.h2.intakeLimits = IntakeLimits(entries = weighed.sumOf { it.second } * 3 / 5)
        cast.h2.restart()
        cast.h2.now += 1.days
        mail.put(cast.a1, cast.h2, items)
        val fetch = NativeMailboxFetch(cast.h2.manager, cast.h2.primitives, cast.h2.sessions, cast.h2.clock)
        fun round() = runBlocking { fetch.round(cast.h2.accountId, mail.mailbox, mail.ticket, mail.limits) }
            .also { cast.h2.checkAgainstRebuild() }

        round()
        val left = mail.slot(cast.a1, cast.h2).size
        assertTrue(left in 1 until ANN_ITEMS, "left $left")
        val taken = anns.count { cast.h2.cipher(it.cipherId) != null }
        assertEquals(ANN_ITEMS - left, taken)
        // Not fetched again that day.
        val requests = mail.requests("GET")
        assertEquals(NativeFetchRound(), round())
        assertEquals(requests, mail.requests("GET"))
        assertEquals(left, mail.slot(cast.a1, cast.h2).size)
        // The device's clock moves back a day: another day, tried again, by that day's share.
        cast.h2.now -= 1.days
        round()
        val leftBefore = mail.slot(cast.a1, cast.h2).size
        assertTrue(leftBefore < left, "left $leftBefore of $left")
        // And forward two: taken, whatever is left.
        cast.h2.now += 2.days
        round()
        assertTrue(mail.slot(cast.a1, cast.h2).isEmpty())
        anns.forEach { assertNotNull(cast.h2.cipher(it.cipherId)) }
    }

    @Test
    fun `a sender of refused objects loses its session, is not served again that day, the writer's share untouched`() =
        runBlocking {
            val cast = cast()
            settleRecorded(cast.devices)
            val row = noteRow("Ann's, handed again")
            cast.a1.saved(NativeChange.NewItem(row, cast.family.toString()))
            settleRecorded(listOf(cast.a1, cast.h1, cast.b1))
            // What Ann's first device hands her second: her entry, which H1 holds already and
            // which counts for nobody; and beside it rows that do not read, which H1 refuses.
            val copies = handOverByHand(cast.a1, cast.a2).bundles.filter { it.entries.isNotEmpty() }
            assertTrue(copies.isNotEmpty())
            val refused = copies + garbage(copies.first())
            cast.h1.intakeLimits = IntakeLimits(entries = SMALL_SHARE)
            cast.h1.restart()
            cast.h1.now += 1.days
            // Ben's device hands H1 those again and again, after its ends.
            var injected = 0
            val counter = AtomicLong()
            val running = link(cast.b1, cast.h1, counter) { message ->
                val again = message !is SessionMessage.Hello && injected < HANDED_AGAIN
                if (again) injected += 1
                val more = if (again) List(COPIES_AT_ONCE) { refused }.flatten() else emptyList()
                listOf(message) + more.map { SessionMessage.BundlePart(it, more = false) }
            }
            try {
                withTimeout(WAIT_MILLIS) {
                    while (running.ends[cast.h1.name] == null) kotlinx.coroutines.delay(POLL_MILLIS)
                }
            } finally {
                running.link.cut()
                running.jobs.forEach { it.cancelAndJoin() }
            }
            assertEquals(NativeSessionEnd.SenderSpent, running.ends[cast.h1.name])
            assertTrue(cast.h1.sessions.isSpent(cast.h1.accountId, cast.b1.device))
            // Ann's own share is untouched: what was refused is the sender's, what H1 held nobody's.
            assertEquals(0L, cast.h1.intakeOf(cast.ann, IntakeKind.Entries))
            assertTrue(cast.h1.intakeOf(cast.ben, IntakeKind.Entries) >= SMALL_SHARE)
            // Not served again that day: a new session with it ends at once.
            assertEquals(NativeSessionEnd.SenderSpent, runOnce(cast.h1, cast.b1))
            // Another day, either way the clock moves: served again.
            cast.h1.now -= 1.days
            assertFalse(cast.h1.sessions.isSpent(cast.h1.accountId, cast.b1.device))
            cast.h1.now += 2.days
            assertFalse(cast.h1.sessions.isSpent(cast.h1.accountId, cast.b1.device))
        }

    @Test
    fun `a guest admits the last host statement that fits and resumes the next day`() {
        val host = shareableHost()
        val guest = inviteGuest(host, "Guest")
        guest.now += 1.days
        val first = host.hostCreate("Today")
        val second = host.hostCreate("Tomorrow")
        val bytes = checkNotNull(host.storedStatement(first))
        val today = Bundle(statements = listOf(PublicBytes(bytes)))
        val tomorrow = Bundle(statements = listOf(PublicBytes(checkNotNull(host.storedStatement(second)))))
        guest.useUp(host.person, IntakeKind.Statements, HOST_STATEMENTS_PER_DAY - bytes.size)
        guest.restart()
        assertFalse(takeByHand(guest, host, today).putOff)
        assertNotNull(guest.storedStatement(first))
        assertEquals(HOST_STATEMENTS_PER_DAY, guest.intakeOf(host.person, IntakeKind.Statements))
        assertTrue(takeByHand(guest, host, tomorrow).putOff)
        assertNull(guest.storedStatement(second))
        guest.now += 1.days
        assertFalse(takeByHand(guest, host, tomorrow).putOff)
        assertNotNull(guest.storedStatement(second))
    }

    @Test
    fun `a host's removal is taken with the host's share used up`() {
        val cast = cast()
        settleRecorded(cast.devices)
        cast.a1.intakeLimits = IntakeLimits(hostStatements = SMALL_SHARE)
        cast.a1.restart()
        cast.a1.useUp(cast.host, IntakeKind.Statements, SMALL_SHARE)
        val cut = cast.h1.hostRemove(RemovalTarget.DeviceCut(cast.c1.device))
        handOver(cast.h1, cast.a1)
        assertTrue(cut in cast.a1.locked { cast.a1.store().statements().statements.keys })
    }

    @Test
    fun `a guest's deviceRemove put off puts off that guest's entries of the arrival and nobody else's`() {
        val cast = cast()
        settleRecorded(cast.devices)
        assertIs<com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer.Signed>(
            runBlocking { cast.a1.removeDevice(cast.a2.device) },
        )
        val anns = noteRow("Ann's, after her removal")
        cast.a1.saved(NativeChange.NewItem(anns, cast.family.toString()))
        val cys = noteRow("Cy's, beside it")
        cast.c1.saved(NativeChange.NewItem(cys, cast.work.toString()))
        settleRecorded(listOf(cast.h1, cast.a1, cast.c1))
        cast.h2.intakeLimits = IntakeLimits(statements = SMALL_SHARE)
        cast.h2.useUp(cast.ann, IntakeKind.Statements, SMALL_SHARE)
        // All that H1 hands H2 now, in one arrival.
        val one = handOverByHand(cast.h1, cast.h2).bundles.reduce { a, b -> a.joinedWith(b) }
        val answer = takeByHand(cast.h2, cast.h1, one)
        assertTrue(answer.putOff)
        val removal = cast.a1.locked { cast.a1.store().statements().statements.keys } -
            cast.h2.locked { cast.h2.store().statements().statements.keys }
        assertTrue(removal.isNotEmpty(), "Ann's removal was taken.")
        // Ann's entry is in no table; Cy's is kept: taken, or waiting for the removal the bundle names.
        val annsEntries = cast.h1.factsOf(cast.family).entries - cast.h2.entriesOf(cast.h1.factsOf(cast.family).auths)
        assertTrue(annsEntries.isNotEmpty())
        cast.h2.assertHoldsNoneOf(annsEntries, emptySet())
        assertNull(cast.h2.cipher(anns.cipherId))
        val cysEntries = cast.h1.factsOf(cast.work).entries
        val kept = cast.h2.rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1).toSet() +
            cast.h2.rows("SELECT hex(objectId) FROM nativeInbox WHERE accountId = ?", 1).toSet()
        assertEquals(cysEntries, cysEntries intersect kept, "Cy's entry was put off with Ann's removal.")
    }

    @Test
    fun `an object that waited is counted once, the sums after it is taken are what they were`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val row = noteRow("First")
        cast.a1.saved(NativeChange.NewItem(row, cast.family.toString()))
        cast.a1.saved(NativeChange.NewItem(noteRow("Second"), cast.family.toString()))
        cast.h2.now += 1.days
        val bundles = handOverByHand(cast.a1, cast.h2).bundles
        val rows = bundles.flatMap { bundle -> bundle.entries.map { bundle to it } }
        assertEquals(2, rows.size)
        val (firstBundle, firstRow) = rows.first()
        val (secondBundle, secondRow) = rows.last()

        // The header and its payload; the deviceAdd beside it, which H2 holds, counts for nobody.
        fun sizeOf(row: BundleEntry): Long = row.header.size.toLong() + (row.payload?.size ?: 0)
        // The second alone: it waits for the first, counted once, against Ann.
        takeByHand(cast.h2, cast.a1, secondBundle.copy(entries = listOf(secondRow), statements = emptyList()))
        assertTrue(cast.h2.inboxCount() > 0)
        val waited = cast.h2.intakeOf(cast.ann, IntakeKind.Entries)
        assertEquals(sizeOf(secondRow), waited)
        // The first: the second is taken with it, judged again for nothing.
        takeByHand(cast.h2, cast.a1, firstBundle.copy(entries = listOf(firstRow), statements = emptyList()))
        assertEquals(0L, cast.h2.inboxCount())
        assertEquals(waited + sizeOf(firstRow), cast.h2.intakeOf(cast.ann, IntakeKind.Entries))
    }

    @Test
    fun `no row is written between two devices of one person, nor in a private account`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val before = cast.a2.intakeRows()
        cast.a1.saved(NativeChange.NewItem(noteRow("Ann's own"), cast.family.toString()))
        session(cast.a1, cast.a2)
        assertEquals(before, cast.a2.intakeRows())
        // A private account: nothing is counted at all.
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        a.saved(NativeChange.NewItem(noteRow("Private")))
        settle(listOf(a, b))
        assertEquals(emptyList(), a.intakeRows() + b.intakeRows())
    }

    @Test
    fun `a file by the rule waits for another day, a file the user opens does not`() = runBlocking {
        val cast = cast()
        settleRecorded(cast.devices)
        val item = cast.a1.addItemWithFiles("Ann's file", cast.family, "photo.jpg" to Random(1).nextBytes(FILE_BYTES))
        val blob = checkNotNull(nativeBlobIdOf((item.attachments.single() as BitwardenCipher.Attachment.Remote).url))
        // Room for the entry, not for its file.
        cast.h1.intakeLimits = IntakeLimits(entries = FILE_BYTES.toLong())
        cast.h1.restart()
        session(cast.a1, cast.h1)
        assertNotNull(cast.h1.cipher(item.cipherId))
        assertTrue(blob.hex !in cast.h1.heldBlobs(), "A file over the share was fetched by the rule.")
        // Opened by the user: fetched, and counted for nothing.
        val counted = cast.h1.intakeOf(cast.ann, IntakeKind.Entries)
        val counter = AtomicLong()
        val running = link(cast.a1, cast.h1, counter)
        try {
            awaitQuiet(counter, running)
            assertTrue(cast.h1.sessions.fetchOnDemand(cast.h1.accountId, blob, WAIT_MILLIS) { _, _ -> })
        } finally {
            running.jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue(blob.hex in cast.h1.heldBlobs())
        assertEquals(counted, cast.h1.intakeOf(cast.ann, IntakeKind.Entries))
    }

    @Test
    fun `ranges of a blob handed out stop at their limit`() = runBlocking {
        val cast = cast()
        settleRecorded(cast.devices)
        val item = cast.h1.addItemWithFiles("Host's file", cast.family, "plan.pdf" to Random(2).nextBytes(FILE_BYTES))
        val blob = checkNotNull(nativeBlobIdOf((item.attachments.single() as BitwardenCipher.Attachment.Remote).url))
        // H1 hands Ann's devices few bytes of blobs more today, Ben's more.
        cast.h1.intakeLimits = IntakeLimits(blobRanges = 2L * FILE_BYTES)
        cast.h1.restart()
        cast.h1.useUp(cast.ann, IntakeKind.BlobRanges, FILE_BYTES.toLong())
        session(cast.h1, cast.a1)
        assertNotNull(cast.a1.cipher(item.cipherId))
        assertTrue(blob.hex !in cast.a1.heldBlobs(), "H1 handed a range over its limit.")
        // Another reader's person has a share of its own.
        session(cast.h1, cast.b1)
        assertTrue(blob.hex in cast.b1.heldBlobs())
    }

    @Test
    fun `a host's device hands its whole list of statements thirty times in a day, and only new ones count`() {
        val cast = cast()
        settleRecorded(cast.devices)
        // A1 takes in little of the host's statements in a day; a day it took nothing of anyone yet.
        cast.a1.intakeLimits = IntakeLimits(hostStatements = HOST_STATEMENTS_SHARE)
        cast.a1.restart()
        cast.a1.now += 1.days
        val list = cast.h1.statementSizes(cast.host)
        // Only the new statement counts against the host. All others are already held.
        assertTrue(list.values.sum() * 3 > HOST_STATEMENTS_SHARE, "The list is too small for the test.")
        var newBytes = 0L
        repeat(HOST_ROUNDS) { round ->
            val before = cast.a1.statementSizes(cast.host)
            cast.h1.hostCreate("Extra $round")
            // A1's row proves it holds the rest: rows still to be left toward it make the whole list go.
            val queued = NativeOutboxIds(statements = before.keys.map(Id::parseHex))
            cast.h1.locked { database ->
                NativeOutbox(database, cast.h1.accountId).add(cast.a1.device, queued, cast.h1.now.toEpochMilliseconds())
            }
            val tips = cast.a1.locked { cast.a1.store().giverState().statementRows.getValue(cast.host).tips.size }
            cast.h1.givenMessages.clear()
            val handed = cast.h1.statementSizes(cast.host)
            val counted = cast.a1.intakeOf(cast.host, IntakeKind.Statements)
            val ends = sessionEnds(cast.h1, cast.a1)
            val crossed = cast.h1.givenMessages
                .filter { it.first == cast.a1.device }
                .mapNotNull { (it.second as? SessionMessage.BundlePart)?.bundle }
                .sumOf { it.statements.size }
            assertTrue(crossed >= before.size - tips, "round $round: $crossed statements went of ${before.size}")
            if (round == 0) {
                val now = cast.a1.intakeOf(cast.host, IntakeKind.Statements)
                println("Measured: H1 hands A1 the host's ${handed.size} statements, ${handed.values.sum()} bytes")
                println("Measured: A1 counts against the host ${now - counted} bytes")
            }
            assertTrue(NativeSessionEnd.SenderSpent !in ends.values, "round $round: $ends")
            // Nothing is put off: A1 holds every statement of the host.
            val after = cast.a1.statementSizes(cast.host)
            assertEquals(handed.keys, after.keys, "round $round")
            newBytes += (after - before.keys).values.sum()
        }
        assertEquals(newBytes, cast.a1.intakeOf(cast.host, IntakeKind.Statements))
        assertTrue(newBytes <= HOST_STATEMENTS_SHARE)
    }

    @Test
    fun `a guest's rows each bring a deviceAdd the receiver holds, and count what the entries weigh`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val rows = (1..GUEST_ROWS).map { noteRow("Row $it", notes = "Ann's row $it") }
        rows.chunked(GUEST_ROWS_SAVED_AT_ONCE).forEach { chunk ->
            cast.a1.saved(*chunk.map { NativeChange.NewItem(it, cast.family.toString()) }.toTypedArray())
        }
        val bundles = handOverByHand(cast.a1, cast.h1).bundles
        val weight = bundles.sumOf { it.entriesWeigh() }
        val beside = bundles.sumOf { it.besideWeigh() }
        assertEquals(GUEST_ROWS, bundles.sumOf { it.entries.size })
        // The entries fit only if already held deviceAdd statements use no additional quota.
        cast.h1.intakeLimits = IntakeLimits(entries = weight + beside / GUEST_ROWS / 2)
        cast.h1.restart()
        cast.h1.now += 1.days
        val answers = bundles.map { takeByHand(cast.h1, cast.a1, it) }
        val counted = cast.h1.intakeOf(cast.ann, IntakeKind.Entries)
        println("Measured: $GUEST_ROWS rows of Ann's entries weigh $weight bytes, the deviceAdd beside them $beside")
        println("Measured: H1 counts against Ann $counted bytes, against nobody else ${cast.h1.intakeRows()}")
        assertTrue(answers.none { it.putOff || it.senderSpent })
        assertEquals(weight, counted)
        rows.forEach { assertNotNull(cast.h1.cipher(it.cipherId)) }
    }

    @Test
    fun `answers to asks no planned row answers stop at the asker's limit, and go on for another person`() {
        val cast = cast()
        settleRecorded(cast.devices)
        val row = noteRow("The host's, its payload asked for", notes = "Asked for")
        cast.h1.saved(NativeChange.NewItem(row, cast.family.toString()))
        // Ann's and Ben's devices take the header alone: each asks H1 for the payload, which no
        // planned row of H1 brings, since their ends and H1's are equal.
        val payload = HashSet<String>()
        listOf(cast.a1, cast.b1).forEach { guest ->
            handOverByHand(cast.h1, guest).bundles.forEach { bundle ->
                payload += bundle.entries.mapNotNull { row -> row.payload?.toByteArray()?.let(::hexOf) }
                val stripped = bundle.copy(
                    entries = bundle.entries.map { it.copy(payload = null) },
                    payloads = emptyList(),
                )
                takeByHand(guest, cast.h1, stripped)
            }
        }
        assertEquals(1, payload.size)
        assertEquals(payload, payload - cast.a1.payloadsHeld())
        assertEquals(payload, payload - cast.b1.payloadsHeld())
        // H1 answers Ann's person no more today; Ben's has its share.
        cast.h1.intakeLimits = IntakeLimits(answers = ANSWERS_SHARE)
        cast.h1.restart()
        cast.h1.useUp(cast.ann, IntakeKind.Answers, ANSWERS_SHARE)
        session(cast.h1, cast.a1)
        assertEquals(payload, payload - cast.a1.payloadsHeld(), "H1 answered Ann's device.")
        assertEquals(ANSWERS_SHARE, cast.h1.intakeOf(cast.ann, IntakeKind.Answers))
        session(cast.h1, cast.b1)
        assertEquals(emptySet(), payload - cast.b1.payloadsHeld(), "H1 did not answer Ben's device.")
        assertTrue(cast.h1.intakeOf(cast.ben, IntakeKind.Answers) > 0)
        // The next day Ann's device is answered too.
        cast.h1.now += 1.days
        session(cast.h1, cast.a1)
        assertEquals(emptySet(), payload - cast.a1.payloadsHeld())
    }

    @Test
    fun `a file fetched by the rule that starts again is counted once that day`() = runBlocking {
        val cast = cast()
        settleRecorded(cast.devices)
        val bytes = Random(3).nextBytes(BIG_FILE_BYTES)
        val item = cast.a1.addItemWithFiles("Ann's large file", cast.family, "scan.pdf" to bytes)
        val blob = checkNotNull(nativeBlobIdOf((item.attachments.single() as BitwardenCipher.Attachment.Remote).url))
        cast.h1.now += 1.days
        // H1 takes the entry first; what it counts of Ann's entries is then known.
        handOverByHand(cast.a1, cast.h1).bundles.forEach { takeByHand(cast.h1, cast.a1, it) }
        assertNotNull(cast.h1.cipher(item.cipherId))
        val entries = cast.h1.intakeOf(cast.ann, IntakeKind.Entries)
        // The fetch is cut after its first piece, and starts again in a session that follows.
        val size = AtomicLong()
        val cut = java.util.concurrent.atomic.AtomicReference<RunningLink>()
        cast.h1.onBlobPiece = { _, piece, received, total ->
            if (piece == blob) size.set(total)
            if (piece == blob && received < total) cut.get()?.link?.cut()
        }
        // Closing the in-memory stream still delivers buffered frames. Keep later
        // pieces off the wire even if the sender gets ahead of the first callback.
        val first = link(cast.a1, cast.h1, AtomicLong()) { message ->
            if (message is SessionMessage.BlobData && message.from > 0uL) emptyList() else listOf(message)
        }.also(cut::set)
        try {
            withTimeout(WAIT_MILLIS) { first.jobs.forEach { it.join() } }
        } finally {
            first.jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue(size.get() > 0, "The first piece was not received.")
        assertTrue(blob.hex !in cast.h1.heldBlobs(), "The fetch was not cut.")
        cast.h1.onBlobPiece = { _, _, _, _ -> }
        val counter = AtomicLong()
        val again = link(cast.a1, cast.h1, counter)
        try {
            awaitQuiet(counter, again)
        } finally {
            again.link.cut()
            again.jobs.forEach { it.cancelAndJoin() }
        }
        assertTrue(blob.hex in cast.h1.heldBlobs())
        assertEquals(entries + size.get(), cast.h1.intakeOf(cast.ann, IntakeKind.Entries))
    }

    @Test
    fun `a new device and its first rows are put off together, whichever share of its person is used up`() {
        val shares = listOf(IntakeKind.Statements to STATEMENTS_PER_DAY, IntakeKind.Entries to ENTRIES_PER_DAY)
        shares.forEach { (spent, bytes) ->
            val cast = cast()
            // Ann's second device, paired on her first: H1 holds neither its deviceAdd nor its rows.
            val rows = (1..NEW_DEVICE_ROWS).map { noteRow("Row $it", notes = "Ann's row $it") }
            cast.a2.saved(*rows.map { NativeChange.NewItem(it, cast.family.toString()) }.toTypedArray())
            val bundle = handOverByHand(cast.a2, cast.h1).bundles.single()
            cast.h1.useUp(cast.ann, spent, bytes)
            val today = cast.h1.intakeRows()
            val answer = takeByHand(cast.h1, cast.a2, bundle)
            assertTrue(answer.putOff, "$spent used up")
            assertNull(cast.h1.storedStatement(cast.a2.device), "$spent used up: the deviceAdd was stored.")
            assertEquals(0L, cast.h1.inboxCount(), "$spent used up: rows wait in the inbox.")
            assertEquals(today, cast.h1.intakeRows(), "$spent used up: something was counted.")
            rows.forEach { assertNull(cast.h1.cipher(it.cipherId)) }
            // The next day the two are taken together, each counted by its kind against Ann.
            cast.h1.now += 1.days
            assertFalse(takeByHand(cast.h1, cast.a2, bundle).putOff)
            val deviceAdd = assertNotNull(cast.h1.storedStatement(cast.a2.device))
            rows.forEach { assertNotNull(cast.h1.cipher(it.cipherId)) }
            assertEquals(deviceAdd.size.toLong(), cast.h1.intakeOf(cast.ann, IntakeKind.Statements))
            assertEquals(bundle.entriesWeigh(), cast.h1.intakeOf(cast.ann, IntakeKind.Entries))
        }
    }

    @Test
    fun `a deviceAdd that came only beside a header that does not read is thrown away as a statement`() {
        val cast = cast()
        cast.a2.saved(NativeChange.NewItem(noteRow("Ann's"), cast.family.toString()))
        val read = handOverByHand(cast.a2, cast.h1).bundles.single()
        val deviceAdd = assertNotNull(read.entries.first().deviceAdd)
        val unreadable = BundleEntry(
            header = PublicBytes(Random(0).nextBytes(UNREADABLE_BYTES)),
            payload = PublicBytes(Random(1).nextBytes(UNREADABLE_BYTES)),
            deviceAdd = deviceAdd,
        )
        // From Ann's first device, which H1 holds: what it sent that does not read is Ann's.
        takeByHand(cast.h1, cast.a1, Bundle(entries = listOf(unreadable)))
        assertEquals(deviceAdd.size.toLong(), cast.h1.intakeOf(cast.ann, IntakeKind.Statements))
        assertEquals(2L * UNREADABLE_BYTES, cast.h1.intakeOf(cast.ann, IntakeKind.Entries))
        // Beside a row that reads too, it is judged there, and taken: counted once, as taken.
        cast.h1.now += 1.days
        takeByHand(cast.h1, cast.a1, read.copy(entries = read.entries + unreadable))
        assertEquals(deviceAdd.size.toLong(), cast.h1.intakeOf(cast.ann, IntakeKind.Statements))
    }

    // ------------------------------------------------------------------------ support

    /** The bytes of the statement [id] that [this] device stores, held or beside a header; null for none. */
    private fun SyncDevice.storedStatement(id: Id): ByteArray? = locked { store().statementBytes(id) }

    /** One session between [a] and [b], until it is quiet. */
    private fun session(
        a: SyncDevice,
        b: SyncDevice,
    ) = runBlocking {
        val counter = AtomicLong()
        val running = link(a, b, counter)
        try {
            awaitQuiet(counter, running)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
            a.restart()
            b.restart()
        }
    }

    /** One session between [a] and [b], until it is quiet, their process state kept: how each ended. */
    private fun sessionEnds(
        a: SyncDevice,
        b: SyncDevice,
    ): Map<String, NativeSessionEnd> = runBlocking {
        val counter = AtomicLong()
        val running = link(a, b, counter)
        try {
            awaitQuiet(counter, running)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
        running.ends.toMap()
    }

    /** A session of [device] with [peer] that nobody on the other side answers: how it ends. */
    private suspend fun runOnce(
        device: SyncDevice,
        peer: SyncDevice,
    ): NativeSessionEnd = withTimeout(WAIT_MILLIS) {
        device.sessions.run(device.accountId, peer.device, MemoryLink(counter = AtomicLong()).b)
    }

    /** One item for each entry [giver] owes [receiver], with nothing else; each with what its entries weigh. */
    private fun oneItemEach(
        giver: SyncDevice,
        receiver: SyncDevice,
    ): List<Pair<ByteArray, Long>> = giver.locked {
        val ends = receiver.locked {
            NativeHanding(receiver.primitives).view(it, receiver.accountId, giver.device, receiver.now)
        }?.ends ?: Ends.None
        val store = giver.store()
        val owed = owedByEnds(store, receiver.device, ends, limit = Int.MAX_VALUE, statementLimit = Int.MAX_VALUE)
        owed.entries.map { entry ->
            leaveItems(store, StoreBytes(store), receiver.device, emptyList(), listOf(entry), withEnds = false)
                .items.single().bundle
        }
    }.map { makeItem(giver, receiver, it) to it.entriesWeigh() }

    private companion object {
        const val SMALL_SHARE = 4_000L
        const val ANN_ITEMS = 8
        const val FILE_BYTES = 6_000
        const val WAIT_MILLIS = 30_000L
        const val HANDED_AGAIN = 4
        const val COPIES_AT_ONCE = 8
        const val POLL_MILLIS = 10L

        // Thirty new `create`s of about 6.6 KB each fit; the whole list three times does not.
        const val HOST_STATEMENTS_SHARE = 210_000L
        const val HOST_ROUNDS = 30
        const val GUEST_ROWS = 1_000
        const val GUEST_ROWS_SAVED_AT_ONCE = 100
        const val ANSWERS_SHARE = 100_000L
        const val BIG_FILE_BYTES = 600_000
        const val NEW_DEVICE_ROWS = 4
        const val UNREADABLE_BYTES = 700
    }
}

private val Id.hex: String get() = toString().uppercase()

/** TEST ONLY: [this] bundle and [other] as one: what a giver could send in one arrival. */
internal fun Bundle.joinedWith(other: Bundle): Bundle = copy(
    removals = (removals.keys + other.removals.keys).associateWith { signer ->
        (removals[signer].orEmpty() + other.removals[signer].orEmpty()).distinct()
    },
    statements = statements + other.statements,
    names = names + other.names,
    boxes = boxes + other.boxes,
    entries = entries + other.entries,
    payloads = payloads + other.payloads,
)

/** TEST ONLY: the rows of `nativeIntake` of [this] device, each as "person|day|kind|bytes". */
internal fun SyncDevice.intakeRows(): List<String> =
    rows("SELECT hex(person), day, kind, bytes FROM nativeIntake WHERE accountId = ? ORDER BY 1, 2, 3", 4)

/** TEST ONLY: what [this] device took in of [person] today, of [kind]. */
internal fun SyncDevice.intakeOf(
    person: Id,
    kind: IntakeKind,
): Long = locked { NativeIntakeStore(it, accountId).used(intakeDay(now)) }.used(person, kind)

/** TEST ONLY: [person]'s share of [kind] on [this] device has [bytes] used today. */
internal fun SyncDevice.useUp(
    person: Id,
    kind: IntakeKind,
    bytes: Long,
) = locked { database ->
    database.transaction {
        NativeIntakeStore(database, accountId).add(
            intakeDay(now),
            listOf(com.artemchep.keyguard.feature.nativeaccount.give.IntakeCharge(person, kind, bytes)),
        )
    }
}

/** TEST ONLY: the headers [this] device holds, as entries or by id, by id in hex. */
internal fun SyncDevice.heldEntryIds(): Set<String> =
    rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1).toSet()

/** TEST ONLY: the payloads [this] device holds, their bytes in hex. */
internal fun SyncDevice.payloadsHeld(): Set<String> =
    rows("SELECT hex(bytes) FROM nativePayload WHERE accountId = ? AND bytes IS NOT NULL", 1).toSet()

/** TEST ONLY: none of [entries] nor [payloads] is in any table of [this] device, the inbox included. */
internal fun SyncDevice.assertHoldsNoneOf(
    entries: Set<String>,
    payloads: Set<String>,
) {
    val held = rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1).toSet()
    assertEquals(emptySet(), held intersect entries, "$this holds a header put off.")
    val waiting = rows("SELECT hex(objectId) FROM nativeInbox WHERE accountId = ?", 1).toSet()
    assertEquals(emptySet(), waiting intersect entries, "$this keeps a header put off in its inbox.")
    val waitingPayloads = rows(
        "SELECT hex(payload) FROM nativeInbox WHERE accountId = ? AND payload IS NOT NULL",
        1,
    ).toSet() + rows("SELECT hex(bytes) FROM nativeInbox WHERE accountId = ?", 1).toSet()
    assertEquals(emptySet(), waitingPayloads intersect payloads, "$this keeps a payload put off in its inbox.")
    assertEquals(emptySet(), payloadsHeld() intersect payloads, "$this holds a payload put off.")
}
