package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.everyRow
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeClockPass
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.usecase.NativeModelUpgrade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Clock

class NativeModelUpgradeTest {
    @Test
    fun unrelatedWritesAndAbortedChangesPreserveThePlan() {
        val reader = copy()
        reader.checkUpgrade(expectPlan = true) {
            driver.execute(null, "INSERT INTO account(accountId, data) VALUES ('other', '{}')", 0)
            database.transaction {
                driver.execute(null, "UPDATE nativeEntry SET whole = 0", 0)
                rollback()
            }
        }
    }

    @Test
    fun committedChangesWithoutAStateBumpForceFreshProjection() {
        val reader = copy()
        reader.checkUpgrade(expectPlan = false) {
            driver.execute(null, "UPDATE nativeEntry SET whole = 0", 0)
            driver.execute(null, "DELETE FROM nativeView", 0)
        }
    }

    @Test
    fun anotherAccountsReservationNeedsNewRowIds() {
        val reader = copy()
        reader.checkUpgrade(expectPlan = false) {
            driver.execute(null, "INSERT INTO account(accountId, data) VALUES ('other', '{}')", 0)
            val reserve = """
                INSERT INTO nativeCopyRow(accountId, rowId, collection, item)
                SELECT 'other', rowId, collection, item FROM nativeCopyRow WHERE item IS NOT NULL LIMIT 1
            """.trimIndent()
            driver.execute(null, reserve, 0)
        }
    }

    @Test
    fun staleProjectionBeforePreparationIsRepairedUnderLock() {
        val reader = copy()
        reader.driver.execute(null, "DELETE FROM nativeView", 0)
        reader.checkUpgrade(expectPlan = false)
    }

    @Test
    fun cancellationAfterArmingAndDuringRevisionUpdatesLeavesNoPartialUpgrade() {
        val reader = copy()
        val before = everyRow(reader.driver)
        reader.manager.failNext("Sync.native", CancellationException("before publish"))
        assertFailsWith<CancellationException> {
            runBlocking { NativeModelUpgrade(reader.manager, testNativeCrypto, reader.clock).run(reader.token) }
        }
        assertEquals(before, everyRow(reader.driver))
        val writer = NativeAccountRows(reader.database, reader.store(), reader.primitives)
        val plan = checkNotNull(writer.prepareUpgrade(reader.now) {})
        var visits = 0
        assertFailsWith<CancellationException> {
            reader.database.transaction {
                writer.publishUpgrade(plan, reader.now) {
                    if (++visits == 250) throw CancellationException("during publish")
                }
            }
        }
        assertEquals(250, visits)
        assertEquals(before, everyRow(reader.driver))
    }

    @Test
    fun retiringTheVaultCancelsAnAlreadyPreparedUpgrade() {
        val reader = copy()
        val before = everyRow(reader.driver)
        val session = Job()
        val closing = object : VaultDatabaseManager by reader.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ) = reader.manager.mutate(tag) { db ->
                if (tag == "Sync.native") session.cancel()
                block(db)
            }
        }
        assertFailsWith<CancellationException> {
            runBlocking { NativeModelUpgrade(closing, testNativeCrypto, reader.clock, session).run(reader.token) }
        }
        assertTrue(session.isCancelled)
        assertEquals(before, everyRow(reader.driver))
    }

    @Test
    fun anAccountRemovedDuringPreparationStaysRemoved() {
        val reader = copy()
        val closing = object : VaultDatabaseManager by reader.manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ) = reader.manager.mutate(tag) { db ->
                if (tag == "Sync.native") db.accountQueries.deleteByAccountId(reader.accountId)
                block(db)
            }
        }
        runBlocking { NativeModelUpgrade(closing, testNativeCrypto, reader.clock).run(reader.token) }
        val states = reader.database.nativeAccountStateQueries
        assertEquals(null, states.getByAccountId(reader.accountId).executeAsOneOrNull())
        assertTrue(reader.rows("SELECT accountId FROM nativeUpgradeGuard WHERE accountId = ?", 1).isEmpty())
    }

    @Test
    fun aRevisionChangeOrInvalidationOfAllAttemptsRequiresFreshReads() {
        val reader = copy()
        reader.checkUpgrade(expectPlan = false) {
            database.nativeAccountStateQueries.raiseRevision(accountId)
        }
        reader.database.nativeAccountStateQueries.updateRowsModel(-1L, reader.accountId)
        reader.checkUpgrade(expectPlan = false) {
            database.nativeUpgradeGuardQueries.invalidateAll()
        }
    }

    @Test
    fun committedTimerChangesAreRepairedWhileRolledBackOnesPreserveTheTicket() {
        val reader = copy()
        val guard = reader.database.nativeUpgradeGuardQueries
        val nonce = byteArrayOf(1)
        guard.arm(reader.accountId, nonce)
        val timer = "UPDATE nativePayload SET dueSince = 1 WHERE rowid = (SELECT min(rowid) FROM nativePayload)"
        reader.database.transaction {
            reader.driver.execute(null, timer, 0)
            assertTrue(!guard.isCurrent(reader.accountId, nonce).executeAsOne())
            rollback()
        }
        assertTrue(guard.isCurrent(reader.accountId, nonce).executeAsOne())
        reader.driver.execute(null, timer, 0)
        assertTrue(!guard.isCurrent(reader.accountId, nonce).executeAsOne())
        reader.checkUpgrade(expectPlan = false)
    }

    private fun copy(): SyncDevice {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val reader = inviteGuest(host, "Reader", CountingDriver(openDriver()))
        val grant = host.hostGrant(family, reader.person, GrantLevel.View)
        host.saved(*Array(512) { NativeChange.NewItem(noteRow("Item $it"), family.toString()) })
        handOver(host, reader)
        host.hostRemove(RemovalTarget.Revoke(grant))
        handOver(host, reader)
        reader.database.nativeAccountStateQueries.updateRowsModel(-1L, reader.accountId)
        return reader
    }

    private fun SyncDevice.checkUpgrade(
        expectPlan: Boolean,
        change: SyncDevice.() -> Unit = {},
    ) {
        val counts = driver as CountingDriver
        counts.rebuildItemReads = 0
        val fixed = object : Clock {
            override fun now() = this@checkUpgrade.now
        }
        val interrupted = object : VaultDatabaseManager by manager {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ) = manager.mutate(tag) { db ->
                if (tag != "Sync.native") return@mutate block(db)
                assertTrue(counts.rebuildItemReads > 0, "No history was read outside publication")
                change()
                // Compare the entire database, including revisions, with a locked adaptive rebuild
                // starting at the same instant as publication.
                val expected = db.transactionWithResult {
                    driver.execute(null, "DELETE FROM nativeUpgradeGuard", 0)
                    val store = store()
                    NativeAccountRows(db, store, primitives).rebuildAdaptive(now)
                    NativeClockPass(primitives).run(db, store, now)
                    rollback(everyRow(driver))
                }
                counts.rebuildItemReads = 0
                val result = block(db)
                assertEquals(expectPlan, counts.rebuildItemReads == 0, "Unexpected locked history reads")
                assertEquals(expected, everyRow(driver))
                result
            }
        }
        runBlocking { NativeModelUpgrade(interrupted, testNativeCrypto, fixed).run(token) }
    }
}
