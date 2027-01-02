package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeCharge
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.loginRow
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutboxIds
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal fun SyncDevice.transfers(
    clock: Clock = this.clock,
    limits: IntakeLimits = IntakeLimits(),
) = NativeDeviceTransfers(manager, testNativeCrypto, snapshots, clock, limits)

internal fun SyncDevice.peer(other: SyncDevice) = NativeTransferPeer(accountId, device, other.device)

class NativeDeviceTransfersTest {
    @Test
    fun changesToLocalRelayStorageRefreshAnOpenQueueEvenWithoutPendingRows() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val storage = NativeRelayStorage(a.manager)
        val rows = a.transfers().queue(a.peer(b)).produceIn(this)
        suspend fun next() = assertNotNull(withTimeout(10.seconds) { rows.receive() })
        try {
            assertTrue(next().relayStorage)
            assertTrue(storage.set(a.accountId, false))
            val off = next()
            assertFalse(off.relayStorage)
            assertEquals(0, off.outgoing.count)
            assertTrue(storage.set(a.accountId, true))
            assertTrue(next().relayStorage)
        } finally {
            rows.cancel()
        }
    }

    @Test
    fun deviceContactUsesOneQueryWithoutMailboxContents() = runBlocking {
        val driver = ReadLog(openDriver())
        val a = firstDevice(driver = driver)
        val b = pairDevice(a, "B")
        val presence = NativeDevicePresence(a.manager, a.sessions)
        driver.queries.clear()
        presence.contact(a.accountId, a.device, b.device).first()
        val query = driver.queries.single { "FROM nativePeer" in it }
        assertTrue("lastMet" in query && "helloLocal" in query)
        assertFalse("SELECT *" in query || "letter" in query || "pageEnds" in query)
    }

    @Test
    fun oneReceiverSummaryAndWaitsReadNoItemsOrUsage() = runBlocking {
        val driver = ReadLog(openDriver())
        val a = firstDevice(driver = driver)
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val first = a.now
        val note = noteRow("Offscreen", notes = "Never show this")
        val edits = a.saved(NativeChange.NewItem(note)).entries
        val detail = a.transfers()
        a.locked { db ->
            val outbox = NativeOutbox(db, a.accountId)
            outbox.clear()
            outbox.add(b.device, NativeOutboxIds(entries = edits), first.toEpochMilliseconds())
            outbox.add(c.device, NativeOutboxIds(statements = listOf(a.device)), 0)
            fun wait(
                peer: Id,
                obj: Int,
                kind: String,
                reason: String,
            ) {
                db.nativeInboxQueries.insertWait(
                    a.accountId,
                    reason,
                    byteArrayOf(),
                    peer.toByteArray(),
                    kind,
                    ByteArray(32) { obj.toByte() },
                )
            }
            wait(b.device, 1, "entry", "header")
            wait(b.device, 1, "payload", "removal")
            wait(b.device, 2, "entry", "statement")
            wait(b.device, 3, "entry", "pass")
            wait(c.device, 1, "entry", "chain")
        }
        driver.queries.clear()
        val queue = assertNotNull(detail.queue(a.peer(b)).first())
        assertEquals(first, queue.outgoing.oldest)
        assertEquals(edits.size, queue.outgoing.count)
        assertEquals(0, queue.outgoing.statements)
        assertFalse(queue.canShowLimits)
        assertEquals(
            mapOf(
                NativeInboxReason.Removal to NativeReceivedChanges(1),
                NativeInboxReason.Key to NativeReceivedChanges(1),
                NativeInboxReason.NextPass to NativeReceivedChanges(1),
            ),
            queue.incoming,
        )
        assertTrue(
            driver.queries.none { sql ->
                listOf("FROM cipher", "nativeEntry", "nativeIntake", "nativePayload", "FROM nativeInbox ")
                    .any { it in sql }
            },
        )
        assertEquals(1, driver.queries.count { "FROM nativeOutbox" in it })
        val inbox = driver.queries.single { "FROM nativeInboxWait" in it }
        assertTrue("i.receivedAt" in inbox)
        assertFalse(listOf("i.bytes", "i.payload", "i.deviceAdd", "i.removals", "i.*").any { it in inbox })
        assertEquals(
            mapOf(NativeInboxReason.Earlier to NativeReceivedChanges(1)),
            detail.queue(a.peer(c)).first()?.incoming,
        )
        assertNull(detail.queue(a.peer(a)).first())
        assertNull(detail.queue(NativeTransferPeer("absent", a.device, b.device)).first())
        assertNull(detail.queue(NativeTransferPeer(a.accountId, c.device, b.device)).first())
        assertNull(detail.queue(a.peer(firstDevice())).first())
        assertNull(detail.usage(a.peer(b)).first())
    }

    @Test
    fun receiptsFollowTheSelectedGiverAndEachObjectsPrimaryReason() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val now = a.now
        fun id(value: Int) = ByteArray(32) { value.toByte() }
        fun receipt(
            peer: Id,
            value: Int,
            kind: String,
            at: Instant,
        ) = a.locked { db ->
            db.nativeInboxQueries.insert(
                a.accountId, peer.toByteArray(), kind, id(value), byteArrayOf(1), null, null, "{}", 0,
                at.toEpochMilliseconds(),
            )
        }
        a.locked { db ->
            fun wait(
                peer: Id,
                value: Int,
                kind: String,
                reason: String,
            ) {
                db.nativeInboxQueries.insertWait(
                    a.accountId,
                    reason,
                    byteArrayOf(),
                    peer.toByteArray(),
                    kind,
                    id(value),
                )
            }
            wait(b.device, 1, "entry", "header")
            wait(b.device, 1, "payload", "removal")
            wait(b.device, 2, "entry", "chain")
            wait(b.device, 2, "entry", "statement")
            wait(b.device, 3, "payload", "header")
            wait(b.device, 4, "payload", "header")
            wait(c.device, 1, "entry", "header")
        }
        receipt(b.device, 1, "entry", now - 5.minutes)
        receipt(b.device, 1, "payload", now - 4.minutes)
        receipt(b.device, 2, "entry", now - 12.minutes)
        receipt(b.device, 3, "payload", now - 9.minutes)
        receipt(b.device, 3, "entry", now - 1.days) // This kind has no wait.
        receipt(c.device, 1, "entry", now - 2.days)
        val stream = a.transfers().queue(a.peer(b)).produceIn(this)
        suspend fun next() = assertNotNull(withTimeout(10.seconds) { stream.receive() }).incoming
        try {
            val first = next()
            assertEquals(NativeReceivedChanges(1, now - 5.minutes), first[NativeInboxReason.Removal])
            assertEquals(NativeReceivedChanges(3, now - 12.minutes), first[NativeInboxReason.Earlier])
            // A receipt-only change refreshes the age without changing any waits.
            receipt(b.device, 4, "payload", now - 18.minutes)
            assertEquals(NativeReceivedChanges(3, now - 18.minutes), next()[NativeInboxReason.Earlier])
            a.locked { db -> db.nativeInboxQueries.delete(a.accountId, b.device.toByteArray(), "payload", id(4)) }
            assertEquals(NativeReceivedChanges(2, now - 12.minutes), next()[NativeInboxReason.Earlier])
            val other = assertNotNull(a.transfers().queue(a.peer(c)).first())
            assertEquals(NativeReceivedChanges(1, now - 2.days), other.incoming[NativeInboxReason.Earlier])
            val account = a.locked { db -> NativeInboxStore(db, a.accountId).reasons() }
            assertEquals(mapOf(NativeInboxReason.Removal to 1, NativeInboxReason.Earlier to 2), account)
        } finally {
            stream.cancel()
        }
    }

    @Test
    fun multipleEditsAndPrivateViewsShareOneShortcutAndARepromptHidesTheTitle() = runBlocking {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val login = loginRow("Bank", password = "Not in details")
        val id = login.cipherId
        val first = a.saved(NativeChange.NewItem(login)).entries
        val edit = NativePartChange.Set("/login/password", text("Changed"))
        val update = a.saved(NativeChange.Parts(id, listOf(edit))).entries
        val view = a.saved(NativeChange.View(id, listOf(NativePartChange.Set("/favorite", "true")))).entries
        val entries = first + update + view
        a.queueOnly(b, entries)
        val transfers = a.transfers()
        val list = assertNotNull(transfers.sending(a.peer(b), 30).first())
        val row = list.items.single()
        assertEquals(id, row.id)
        assertEquals("Bank", row.name)
        assertFalse("Bank" in list.toString())
        assertEquals(entries.size, row.count)
        assertEquals(0, list.otherChanges)

        val protect = NativePartChange.Set("/reprompt", text("Password"), whole = true)
        a.saved(NativeChange.Parts(id, listOf(protect)))
        val hidden = assertNotNull(transfers.sending(a.peer(b), 30).first()).items.single()
        assertTrue(hidden.reprompt)
        assertNull(hidden.name)
        // A stale private lookup is never enough to name or link an item.
        a.driver.execute(null, "UPDATE nativeView SET item = zeroblob(16)", 0)
        a.queueOnly(b, view)
        val unknown = assertNotNull(transfers.sending(a.peer(b), 30).first())
        assertTrue(unknown.items.isEmpty())
        assertEquals(view.size, unknown.otherChanges)
    }

    @Test
    fun tiedPagesUseBoundedCipherReadsAndTheWholeQueueCount() = runBlocking {
        val driver = ReadLog(openDriver())
        val a = firstDevice(driver = driver)
        val b = pairDevice(a, "B")
        val notes = List(65) { noteRow("Note $it") }
        val edits = a.saved(*notes.map { NativeChange.NewItem(it) }.toTypedArray()).entries
        a.queueOnly(b, edits)
        val transfers = a.transfers()
        driver.queries.clear()
        val page = assertNotNull(transfers.sending(a.peer(b), 30).first())
        assertEquals(edits.size, page.outgoing.count)
        assertTrue(page.hasMore)
        assertEquals(30, page.items.size)
        val ciphers = driver.queries.filter { "FROM cipher" in it }
        assertEquals(1, ciphers.size)
        assertEquals(30, ciphers.single().count { it == '?' })
        assertTrue(driver.queries.none { "nativePayload" in it || "nativeEntry.bytes" in it || "e.bytes" in it })
        val all = assertNotNull(transfers.sending(a.peer(b), 150).first())
        assertEquals(page.items.map { it.id }, all.items.take(30).map { it.id })
        assertEquals(notes.map { it.cipherId }.toSet(), all.items.map { it.id }.toSet())
        assertEquals(edits.size, all.items.sumOf { it.count })
        assertFalse(all.hasMore)
        assertEquals(0, page.otherChanges)

        // Queued entries can outlive their visible items.
        a.locked { db ->
            db.transaction { page.items.forEach { db.cipherQueries.deleteByCipherId(it.id) } }
        }
        val unnamed = assertNotNull(transfers.sending(a.peer(b), 30).first())
        assertTrue(unnamed.hasMore)
        assertTrue(unnamed.items.isEmpty())
        assertEquals(page.items.sumOf { it.count }, unnamed.otherChanges)
        val rest = assertNotNull(transfers.sending(a.peer(b), 150).first())
        assertEquals(unnamed.otherChanges, rest.otherChanges)
        assertEquals(all.items.drop(30), rest.items)
    }

    @Test
    fun openQueueDropsHiddenPurgedAndRemovedAccess() = runBlocking<Unit> {
        val a = firstDevice()
        val b = pairDevice(a, "B")
        val note = noteRow("Trip")
        val entries = a.saved(NativeChange.NewItem(note)).entries
        a.queueOnly(b, entries)
        val transfers = a.transfers()
        val stream = transfers.sending(a.peer(b), 30).produceIn(this)
        suspend fun next() = withTimeout(10.seconds) { stream.receive() }
        try {
            assertEquals("Trip", next()?.items?.single()?.name)
            val profiles = a.database.profileQueries
            val profile = profiles.getByAccountId(a.accountId).executeAsOne()
            profiles.insert(profile.data_.copy(hidden = true), profile.accountId, profile.profileId)
            assertNull(next())
            profiles.insert(profile.data_, profile.accountId, profile.profileId)
            assertEquals("Trip", next()?.items?.single()?.name)
            checkNotNull(a.testAccount).purge(listOf(checkNotNull(ItemIds.item(note.cipherId))))
            assertTrue(assertNotNull(next()).items.isEmpty())
            a.queueOnly(b, entries)
            val stale = assertNotNull(transfers.sending(a.peer(b), 30).first())
            assertTrue(stale.items.isEmpty())
            assertEquals(entries.size, stale.otherChanges)
            a.removeDevice(b.device)
            assertNull(transfers.queue(a.peer(b)).first())
            assertNull(transfers.sending(a.peer(b), 30).first())
        } finally {
            stream.cancel()
        }
    }

    @Test
    fun aRevokeStopsNamingTheItemToThatPeerButCountsTheQueuedVaultChanges() = runBlocking {
        val share = smallShare()
        val owner = share.host
        val ann = share.ann
        val second = pairDevice(owner, "Second")
        val note = noteRow("Shared")
        val entries = owner.saved(NativeChange.NewItem(note, share.family.toString())).entries
        owner.queueOnly(ann, entries)
        val transfers = owner.transfers()
        val peer = owner.peer(ann)
        assertEquals("Shared", transfers.sending(peer, 30).first()?.items?.single()?.name)
        val revoke = owner.hostRemove(RemovalTarget.Revoke(share.grant))
        val cut = owner.hostRemove(RemovalTarget.DeviceCut(second.device))
        owner.queueOnly(ann, entries, listOf(revoke, cut))
        val after = assertNotNull(transfers.sending(peer, 30).first())
        assertTrue(after.items.isEmpty())
        assertEquals(entries.size, after.otherChanges)
        assertEquals(2, after.outgoing.statements)
        assertEquals(1, after.outgoing.revocations)
        assertEquals(1, after.outgoing.deviceRemovals)
        assertTrue(after.outgoing.includesRemoval)
        assertEquals(after.outgoing, transfers.queue(peer).first()?.outgoing)
    }

    @Test
    fun theOwnerSeesEachPersonsSeparateAllowancesAndTheViewRollsOverAtUtcMidnight() = runBlocking {
        val share = smallShare()
        val owner = share.host
        val ann = share.ann
        val second = pairDevice(owner, "Tablet")
        val now = AtomicReference(Instant.parse("2026-12-31T23:59:59.950Z"))
        val clock = object : Clock {
            override fun now(): Instant = now.get()
        }
        val limits = IntakeLimits(statements = 21, entries = 32, answers = 43, blobRanges = 54, hostStatements = 105)
        val transfers = owner.transfers(clock, limits)
        val today = intakeDay(now.get())
        owner.locked { db ->
            val intake = NativeIntakeStore(db, owner.accountId)
            intake.add(
                today,
                listOf(
                    IntakeCharge(owner.person, IntakeKind.Statements, 85),
                    IntakeCharge(ann.person, IntakeKind.Statements, 8),
                    IntakeCharge(ann.person, IntakeKind.Entries, 32),
                    IntakeCharge(ann.person, IntakeKind.Answers, 5),
                    IntakeCharge(ann.person, IntakeKind.BlobRanges, 11),
                    IntakeCharge(ann.device, IntakeKind.Entries, 99),
                ),
            )
            intake.add(today - 1, listOf(IntakeCharge(ann.person, IntakeKind.Answers, 500)))
        }
        val peer = owner.peer(ann)
        assertTrue(assertNotNull(transfers.queue(peer).first()).canShowLimits)
        assertFalse(assertNotNull(ann.transfers().queue(ann.peer(owner)).first()).canShowLimits)
        assertNull(ann.transfers().usage(ann.peer(owner)).first())
        val own = assertNotNull(transfers.usage(owner.peer(second)).first())
        assertEquals(NativePersonUsage.Amount(IntakeKind.Statements, 85, 105), own.amounts.first())
        val stream = transfers.usage(peer).produceIn(this)
        try {
            val usage = assertNotNull(withTimeout(10.seconds) { stream.receive() })
            assertEquals(listOf(8L, 32L, 5L, 11L), usage.amounts.map { it.used })
            assertEquals(listOf(21L, 32L, 43L, 54L), usage.amounts.map { it.limit })
            assertEquals(Instant.parse("2027-01-01T00:00:00Z"), usage.reset)
            now.set(usage.reset)
            val next = assertNotNull(withTimeout(10.seconds) { stream.receive() })
            assertTrue(next.amounts.all { it.used == 0L })
            assertEquals(usage.reset + 1.days, next.reset)
            owner.hostRemove(RemovalTarget.DeviceCut(ann.device))
            assertNull(withTimeout(10.seconds) { stream.receive() })
        } finally {
            stream.cancel()
        }
    }

    private class ReadLog(private val delegate: SqlDriver) : SqlDriver by delegate {
        val queries = mutableListOf<String>()

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            queries.add(sql)
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }
}

internal fun SyncDevice.queueOnly(
    other: SyncDevice,
    entries: List<Id>,
    statements: List<Id> = emptyList(),
) {
    locked { db ->
        val outbox = NativeOutbox(db, accountId)
        outbox.removeAll(other.device)
        outbox.add(other.device, NativeOutboxIds(statements, entries), now.toEpochMilliseconds())
    }
}
