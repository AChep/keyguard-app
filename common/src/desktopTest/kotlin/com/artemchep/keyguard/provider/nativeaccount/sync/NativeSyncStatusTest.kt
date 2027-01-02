package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.usecase.SupervisorRead
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeCharge
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What the sync screens read of a native account's tables, under its lock: what waits to be sent
 * for each device, what waits on this device by reason, whose share of today is used up, and
 * whether a sync runs. Each shows again as the tables change.
 */
class NativeSyncStatusTest {
    @Test
    fun `what waits for each device that is offline shows, and goes once a session gave it`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        settle(listOf(a, b, c))
        val status = a.syncStatus()
        a.saved(NativeChange.NewItem(noteRow("One")))
        val forB = a.outbox(b.device).size
        val forC = a.outbox(c.device).size
        assertTrue(forB > 0 && forC > 0, "Nothing waits: $forB for B, $forC for C.")

        val waiting = status.await(a) { snapshot -> snapshot.outbox.sumOf { it.count } == forB + forC }
        assertEquals(setOf(b.device, c.device), waiting.outbox.map { it.device }.toSet())
        assertEquals(forB, waiting.outbox.single { it.device == b.device }.count)
        assertEquals(forC, waiting.outbox.single { it.device == c.device }.count)
        // Written as it was saved, by the device's clock.
        waiting.outbox.forEach { assertTrue(it.oldest <= a.now, "Oldest ${it.oldest}, now ${a.now}.") }
        // No link, no sync, no relay.
        assertFalse(waiting.running)
        assertFalse(waiting.syncing)
        assertNull(waiting.relay)
        assertEquals(emptyMap(), waiting.inbox)

        // A session with B gives it all: what waits for B goes, what waits for C stays.
        val counter = AtomicLong()
        val running = link(a, b, counter)
        try {
            val connected = status.await(a) { it.presence[b.device]?.connected == true }
            assertTrue(connected.presence[c.device]?.connected != true)
            awaitQuiet(counter, running)
            val after = status.await(a) { snapshot -> snapshot.outbox.none { it.device == b.device } }
            val forCBefore = waiting.outbox.single { it.device == c.device }
            assertEquals(listOf(NativeOutboxWait(c.device, forC, forCBefore.oldest)), after.outbox)
        } finally {
            running.link.cut()
            running.jobs.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun `changes that come before what they follow wait for earlier changes, and go once it comes`() =
        runBlocking<Unit> {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            settle(listOf(a, b))
            val status = b.syncStatus()
            val item = noteRow("Item", notes = "Value 0")
            a.saved(NativeChange.NewItem(item))
            repeat(EDITS) { index ->
                val value = NativePartChange.Set("/notes", text("Value ${index + 1}"))
                a.saved(NativeChange.Parts(item.cipherId, listOf(value)))
            }
            val rows = handOverByHand(a, b).bundles.flatMap { it.entries }
            // The last ones first: each waits for the one before it.
            takeByHand(b, a, Bundle(entries = rows.drop(1)))
            val count = b.inboxCount().toInt()
            assertTrue(count > 0)

            val waiting = status.await(b) { it.inbox.isNotEmpty() }
            assertEquals(mapOf(NativeInboxReason.Earlier to count), waiting.inbox)

            takeByHand(b, a, Bundle(entries = rows.take(1)))
            status.await(b) { it.inbox.isEmpty() }
        }

    @Test
    fun `a change that names a removal this device lacks waits for the removal, and goes once it comes`() =
        runBlocking<Unit> {
            val a = firstDevice("A")
            val b = pairDevice(a, "B")
            val c = pairDevice(a, "C")
            settle(listOf(a, b, c))
            assertIs<NativeHostAnswer.Signed>(a.removeDevice(c.device))
            a.saved(NativeChange.NewItem(noteRow("After the removal")))
            val bundle = handOverByHand(a, b).bundles.single()
            assertTrue(bundle.removals.isNotEmpty())
            val status = b.syncStatus()

            takeByHand(b, a, bundle.copy(statements = emptyList()))
            val waiting = status.await(b) { it.inbox.isNotEmpty() }
            assertEquals(mapOf(NativeInboxReason.Removal to b.inboxCount().toInt()), waiting.inbox)

            takeByHand(b, a, Bundle(statements = bundle.statements))
            status.await(b) { it.inbox.isEmpty() }
        }

    @Test
    fun `an object counts once whoever handed it, by what it waits for most`() = runBlocking {
        val a = firstDevice("A")
        val status = a.syncStatus()
        val one = Id.of(byteArrayOf(1))
        val two = Id.of(byteArrayOf(2))
        val object1 = Id.of(byteArrayOf(10))
        val object2 = Id.of(byteArrayOf(11))
        a.locked { database ->
            val queries = database.nativeInboxQueries
            fun wait(
                kind: String,
                giver: Id,
                objectKind: String,
                id: Id,
                on: ByteArray = ByteArray(0),
            ) = queries.insertWait(a.accountId, kind, on, giver.toByteArray(), objectKind, id.toByteArray())
            // An entry with no key, from two givers.
            wait("statement", one, "entry", object1)
            wait("statement", two, "entry", object1)
            // An entry that waits for a removal and a statement.
            wait("statement", one, "entry", object2)
            wait("removal", one, "entry", object2, on = byteArrayOf(7))
        }
        val waiting = status.await(a) { it.inbox.isNotEmpty() }
        assertEquals(mapOf(NativeInboxReason.Key to 1, NativeInboxReason.Removal to 1), waiting.inbox)
    }

    @Test
    fun `an object counts once whatever it waits as, by what it waits for most`() = runBlocking {
        val a = firstDevice("A")
        val status = a.syncStatus()
        val giver = Id.of(byteArrayOf(1))
        val header = Id.of(byteArrayOf(10))
        val withPayload = Id.of(byteArrayOf(11))
        a.locked { database ->
            val queries = database.nativeInboxQueries
            fun wait(
                kind: String,
                objectKind: String,
                id: Id,
                on: ByteArray = ByteArray(0),
            ) = queries.insertWait(a.accountId, kind, on, giver.toByteArray(), objectKind, id.toByteArray())
            // A header with no key, as an entry of its chain and by id.
            wait("statement", "entry", header)
            wait("statement", "named", header)
            // An entry with no key, and its payload, which waits for the header.
            wait("statement", "entry", withPayload)
            wait("header", "payload", withPayload, on = withPayload.toByteArray())
        }
        val waiting = status.await(a) { it.inbox.isNotEmpty() }
        assertEquals(mapOf(NativeInboxReason.Key to 1, NativeInboxReason.Earlier to 1), waiting.inbox)
    }

    @Test
    fun `what an object waits for reads as one reason`() {
        fun reason(
            kind: String,
            vararg waits: String,
        ) = NativeInboxStore.reasonOf(listOf(kind), waits.toList())
        // `give.EntryAnswer.NoKey`: a statement alone.
        assertEquals(NativeInboxReason.Key, reason("entry", "statement"))
        assertEquals(NativeInboxReason.Key, reason("named", "statement"))
        // A plain wait, and one outside a cut-off.
        assertEquals(NativeInboxReason.Earlier, reason("entry", "statement", "chain", "header"))
        assertEquals(NativeInboxReason.Earlier, reason("entry", "chain", "statement"))
        // A payload without its header, and a statement that waits for one before it.
        assertEquals(NativeInboxReason.Earlier, reason("payload", "header"))
        assertEquals(NativeInboxReason.Earlier, reason("statement", "statement"))
        // A removal its bundle named comes first.
        assertEquals(NativeInboxReason.Removal, reason("entry", "removal"))
        assertEquals(NativeInboxReason.Removal, reason("entry", "statement", "removal", "header"))
        // A payload offered again.
        assertEquals(NativeInboxReason.NextPass, reason("payload", "pass"))
        // An object that waits as more than one kind: what the most pressing of them waits for.
        fun reasonOfKinds(
            kinds: List<String>,
            vararg waits: String,
        ) = NativeInboxStore.reasonOf(kinds, waits.toList())
        assertEquals(NativeInboxReason.Earlier, reasonOfKinds(listOf("entry", "payload"), "statement", "header"))
        assertEquals(NativeInboxReason.Key, reasonOfKinds(listOf("entry", "named"), "statement"))
    }

    @Test
    fun `a person whose share of today is used up shows, and one under it, or of another day, does not`() =
        runBlocking {
            val owner = shareableHost()
            val a = inviteGuest(owner, "A")
            val status = a.syncStatus()
            val host = owner.person
            val ann = Id.of(byteArrayOf(1))
            val ben = Id.of(byteArrayOf(2))
            val cat = Id.of(byteArrayOf(3))
            val dan = Id.of(byteArrayOf(4))
            val limits = IntakeLimits()
            val today = intakeDay(a.now)
            a.locked { database ->
                val store = NativeIntakeStore(database, a.accountId)
                store.add(
                    today,
                    listOf(
                        IntakeCharge(host, IntakeKind.Statements, (8L shl 20) - 1),
                        IntakeCharge(ann, IntakeKind.Statements, limits.statements),
                        IntakeCharge(ben, IntakeKind.Entries, limits.entries - 1),
                        // What this device hands out is not what it takes in.
                        IntakeCharge(cat, IntakeKind.Answers, limits.answers),
                        IntakeCharge(dan, IntakeKind.Entries, limits.entries),
                    ),
                )
                // Yesterday's share is spent no more.
                store.add(intakeDay(a.now - 1.days), listOf(IntakeCharge(ben, IntakeKind.Entries, limits.entries)))
            }
            val snapshot = status.await(a) { it.overLimit.isNotEmpty() }
            assertEquals(listOf(ann, dan), snapshot.overLimit)
            a.locked { database ->
                val store = NativeIntakeStore(database, a.accountId)
                store.add(today, listOf(IntakeCharge(host, IntakeKind.Statements, 1)))
            }
            assertEquals(listOf(ann, dan, host).sorted(), status.await(a) { host in it.overLimit }.overLimit)
        }

    @Test
    fun `a day begins at midnight, UTC, by the clock given`() = runTest {
        // An hour before midnight, by a clock that moves with the test's time.
        val start = Instant.fromEpochSeconds(20_000L * 1.days.inWholeSeconds) - 1.hours
        val clock = object : Clock {
            override fun now(): Instant = start + testScheduler.currentTime.milliseconds
        }
        val starts = intakeDayStarts(clock)
            .take(2)
            .map { clock.now() }
            .toList()
        assertEquals(listOf(start + 1.hours, start + 1.hours + 1.days), starts)
        assertEquals(listOf(20_000L, 20_001L), starts.map(::intakeDay))
    }

    @Test
    fun `a sync that runs shows while the watchdog counts it`() = runBlocking<Unit> {
        val a = firstDevice("A")
        val tasks = MutableStateFlow<Map<AccountTask, Set<AccountId>>>(emptyMap())
        val supervisor = object : SupervisorRead {
            override fun get(): Flow<Map<AccountTask, Set<AccountId>>> = tasks

            override fun get(accountTask: AccountTask): Flow<Set<AccountId>> = tasks.map { it[accountTask].orEmpty() }
        }
        val status = a.syncStatus(supervisor = supervisor)
        assertFalse(status.await(a) { true }.syncing)
        tasks.value = mapOf(AccountTask.SYNC to setOf(AccountId("another")))
        tasks.value = mapOf(AccountTask.SYNC to setOf(AccountId(a.accountId)))
        status.await(a) { it.syncing }
        tasks.value = emptyMap()
        status.await(a) { !it.syncing }
    }

    @Test
    fun `why the last sync of the account failed shows until one ends well`() = runBlocking<Unit> {
        val a = firstDevice("A")
        val failures = NativeSyncFailures()
        val status = a.syncStatus(failures = failures)
        val failure = BitwardenMeta.LastSyncResult.Failure(a.now, causeCode = SyncFailureCause.SYNC.code)
        failures.recordRun("another", failure)
        assertNull(status.await(a) { true }.syncFailure)
        failures.recordRun(a.accountId, failure)
        assertEquals(failure, status.await(a) { it.syncFailure != null }.syncFailure)
        failures.recordRun(a.accountId, null)
        status.await(a) { it.syncFailure == null }
    }

    private companion object {
        const val EDITS = 3
    }
}

/** TEST ONLY: the sync of [this] device's accounts as the screens read it, without links unless given. */
internal fun SyncDevice.syncStatus(
    supervisor: SupervisorRead? = null,
    failures: NativeSyncFailures = NativeSyncFailures(),
): NativeSyncStatus = NativeSyncStatus(
    db = manager,
    links = null,
    presence = NativeDevicePresence(manager, sessions),
    itemWaits = NativeItemWaits(manager, testNativeCrypto),
    supervisor = supervisor,
    clock = clock,
    failures = failures,
)

/** TEST ONLY: the first snapshot of [device]'s account that [predicate] accepts. */
internal suspend fun NativeSyncStatus.await(
    device: SyncDevice,
    predicate: (NativeSyncSnapshot) -> Boolean,
): NativeSyncSnapshot = withTimeout(30.seconds) { status(device.accountId).first(predicate) }
