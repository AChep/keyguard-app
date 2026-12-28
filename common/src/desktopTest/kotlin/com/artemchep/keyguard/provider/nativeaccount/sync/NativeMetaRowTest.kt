package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.Query
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.usecase.SyncByNativeAccountTokenImpl
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * What the `meta` row of a native account says of its last sync: that it went well, or that this
 * device can sync the account no more, as it was removed or its app is too old.
 */
@Suppress("TooManyFunctions") // One test for each way the row comes to say it, and the helpers they share.
class NativeMetaRowTest {
    @Test
    fun `a device that takes its removal says so, and keeps when it last synced`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        // A device that was just added is none that was removed.
        val before = b.meta()
        assertEquals(BitwardenMeta.LastSyncResult.Success, before.lastSyncResult)

        b.now += 1.hours
        takeByHand(b, a, Bundle(statements = listOf(a.removalOf(b))))
        b.assertFailed(SyncFailureCause.DEVICE_REMOVED, before)
        // The one that removed it syncs on.
        assertEquals(BitwardenMeta.LastSyncResult.Success, a.meta().lastSyncResult)
        b.assertStaysAsItIs()
    }

    @Test
    fun `a device that finds its removal in its mailbox says so`() {
        val mail = TestMail()
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        val before = b.meta()
        NativeLeaveRunner(a, mail).use { runner ->
            a.removalOf(b)
            assertTrue(runner.leaveDue())
        }
        b.now += 1.hours
        runBlocking {
            NativeMailboxFetch(b.manager, b.primitives, b.sessions, b.clock)
                .round(b.accountId, mail.mailbox, mail.ticket, mail.limits)
        }
        b.assertFailed(SyncFailureCause.DEVICE_REMOVED, before)
    }

    @Test
    fun `a device that removes itself says so`() {
        val a = firstDevice("A")
        pairDevice(a, "B")
        val before = a.meta()
        a.now += 1.hours
        a.removalOf(a)
        a.assertFailed(SyncFailureCause.DEVICE_REMOVED, before)
        a.assertStaysAsItIs()
        assertEquals(NativeSaveAnswer.Refused(NativeRefusal.Stopped), a.save(newItem()))
        a.assertFailed(SyncFailureCause.DEVICE_REMOVED, before)
    }

    @Test
    fun `an app too old for the account says so, until a newer one syncs it`() {
        val a = firstDevice("A")
        val before = a.meta()
        a.now += 1.hours
        a.raiseMinimum()
        a.assertFailed(SyncFailureCause.VAULT_TOO_NEW, before)
        a.assertStaysAsItIs()
        assertIs<NativeSaveAnswer.Refused>(a.save(newItem()))
        a.assertFailed(SyncFailureCause.VAULT_TOO_NEW, before)

        // B's account is one this build is new enough for, with the row an older build left.
        val b = firstDevice("B")
        b.database.metaQueries.insert(accountId = b.accountId, data = a.meta().copy(accountId = b.accountId))
        b.restart()
        b.now += 1.days
        val now = b.now
        b.sync()
        val after = b.meta()
        assertEquals(BitwardenMeta.LastSyncResult.Success, after.lastSyncResult)
        assertTrue(checkNotNull(after.lastSyncTimestamp) >= now)
    }

    @Test
    fun `a removed device says so also where its app is too old`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        a.raiseMinimum()
        val settings = checkNotNull(a.locked { a.store().keptStatementBytes() }).map(::PublicBytes)
        val before = b.meta()
        b.now += 1.hours
        // A device that stopped takes no arrival: the statements are put beside its removal by hand.
        b.removalOf(b)
        b.database.transaction {
            val store = b.store()
            settings.forEach { store.takeStatement(it.toByteArray(), b.now) }
            assertTrue(store.isStopped() && store.isBelowMinimum())
            NativeAccountRows(b.database, store, b.primitives).writeMeta(b.now)
        }
        b.assertFailed(SyncFailureCause.DEVICE_REMOVED, before)
    }

    @Test
    fun `an account without a device of its own is none that was removed`() {
        val a = firstDevice("A")
        val token = a.token.copy(device = null, deviceKeys = null)
        a.database.accountQueries.insert(accountId = a.accountId, data = token)
        a.now += 1.hours
        val now = a.now
        a.sync(token = token)
        val meta = a.meta()
        assertEquals(BitwardenMeta.LastSyncResult.Success, meta.lastSyncResult)
        assertTrue(checkNotNull(meta.lastSyncTimestamp) >= now)
    }

    @Test
    fun `a sync with nothing to do loads no statements`() {
        val driver = CountingDriver(openDriver())
        val a = firstDevice("A", driver = driver)
        // Not those of the fixture, which check each hit against a load.
        val snapshots = NativeStatementSnapshots()
        // The first one publishes what it loaded: the next ones find it.
        a.sync(snapshots = snapshots)
        val loads = driver.statementLoads.get()
        repeat(3) {
            a.now += 1.hours
            val now = a.now
            a.sync(snapshots = snapshots)
            assertTrue(checkNotNull(a.meta().lastSyncTimestamp) >= now)
        }
        assertEquals(0L, driver.statementLoads.get() - loads)
    }

    private fun SyncDevice.meta(): BitwardenMeta = database.metaQueries.getByAccountId(accountId).executeAsOne().data_

    /** The removal of [device], signed and taken by [this] one. */
    private fun SyncDevice.removalOf(device: SyncDevice): PublicBytes {
        val answer = runBlocking { removeDevice(device.device) }
        val removal = assertIs<NativeHostAnswer.Signed>(answer).statements.single()
        return PublicBytes(checkNotNull(locked { store().statementBytes(removal) }))
    }

    /** [this] device takes a minimum version its build does not have. */
    private fun SyncDevice.raiseMinimum() {
        takeByHand(this, this, Bundle(statements = listOf(laterBuildSettings(2uL))))
    }

    private fun newItem() = NativeChange.NewItem(noteRow("Bank"))

    private fun SyncDevice.sync(
        token: NativeAccountToken = this.token,
        snapshots: NativeStatementSnapshots = this.snapshots,
    ) = runBlocking {
        val sync = SyncByNativeAccountTokenImpl(
            db = manager,
            crypto = testNativeCrypto,
            clock = clock,
            blobs = blobs,
            snapshots = snapshots,
        )
        sync(token).bind()
    }

    private fun SyncDevice.assertFailed(
        cause: SyncFailureCause,
        before: BitwardenMeta,
    ) {
        val meta = meta()
        val failure = assertIs<BitwardenMeta.LastSyncResult.Failure>(meta.lastSyncResult)
        assertEquals(cause.code, failure.causeCode)
        assertNull(failure.reason)
        assertTrue(failure.timestamp > checkNotNull(before.lastSyncTimestamp))
        assertEquals(before.lastSyncTimestamp, meta.lastSyncTimestamp)
    }

    /** Neither a sync nor a rebuild writes the row again, also after a restart. */
    private fun SyncDevice.assertStaysAsItIs() {
        val row = meta()
        var writes = 0
        val listener = Query.Listener { writes++ }
        val query = database.metaQueries.getByAccountId(accountId)
        query.addListener(listener)
        try {
            repeat(2) {
                now += 1.days
                sync()
                locked { NativeAccountRows(it, store(), primitives).rebuild(now) }
                restart()
            }
        } finally {
            query.removeListener(listener)
        }
        assertEquals(row, meta())
        assertEquals(0, writes)
    }
}
