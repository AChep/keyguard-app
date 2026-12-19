package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.usecase.ResetAllWatchtowerAlertImpl
import com.artemchep.keyguard.test.TestGetCheckPinPasswords
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchtowerFileBackedRecoveryTest {
    /** Reconstruct the on-disk schema before the entry icon and editor draft migrations. */
    private suspend fun WatchtowerFileBackedFixture.prepareVersion35() {
        database().transaction {
            sqlDriver.execute(null, "DROP TABLE editorDraft", 0)
            sqlDriver.execute(null, "ALTER TABLE send DROP COLUMN dataRevCounter", 0)
            sqlDriver.execute(null, "DROP TABLE entryIcon", 0)
            sqlDriver.execute(null, "PRAGMA user_version = 35", 0)
        }
    }

    @Test
    fun `an existing version 35 vault keeps its read alerts across a whole-vault rescan and reopen`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val processor = wholeVaultAlerts(MutableStateFlow("1"))
        withTempDirectory("watchtower-legacy-alerts") { path ->
            val file = path.resolve("vault.db").toFile()
            val send = BitwardenSend(
                accountId = WATCHTOWER_TEST_ACCOUNT.id,
                sendId = "legacy-send",
                accessId = "access",
                revisionDate = WATCHTOWER_TEST_DAY,
                service = BitwardenService(),
                name = "Legacy Send",
                notes = null,
                accessCount = 0,
            )
            val initial = WatchtowerFileBackedFixture(file, this, dispatcher, dispatcher)
            val original = try {
                initial.seed(logins = 1)
                initial.database().sendQueries.insert(data = send, sendId = send.sendId, accountId = send.accountId)
                val queries = initial.database().watchtowerThreatQueries
                queries.upsert(
                    value = "login-0",
                    threat = true,
                    cipherId = "login-0",
                    type = processor.type,
                    reportedAt = WATCHTOWER_TEST_DAY,
                    version = "legacy",
                    cipherDataRevCounter = 0L,
                )
                queries.markAsRead("login-0")
                initial.prepareVersion35()
                assertEquals(35L, initial.schemaVersion)
                queries.getThreats().executeAsOne().also { assertTrue(it.read) }
            } finally {
                initial.close()
            }

            val reopened = WatchtowerFileBackedFixture(file, this, dispatcher, dispatcher)
            try {
                val db = reopened.database()
                assertEquals(Database.Schema.version, reopened.schemaVersion)
                assertEquals(watchtowerLogin(0), db.cipherQueries.getByCipherId("login-0").executeAsOne().data_)
                val migrated = db.sendQueries.getBySendId(send.sendId).executeAsOne()
                assertEquals(send, migrated.data_)
                assertEquals(0L, migrated.dataRevCounter)
                val queries = db.watchtowerThreatQueries
                assertEquals(original, queries.getThreats().executeAsOne())
                reopened.start(listOf(processor))
                advanceUntilIdle()
                assertEquals(original.copy(version = "1"), queries.getThreats().executeAsOne())
            } finally {
                reopened.close()
            }
        }
    }

    @Test
    fun `cancelling a whole-vault write leaves the previous alerts visible`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val version = MutableStateFlow("1")
        val processor = wholeVaultAlerts(version)
        withTempDirectory("watchtower-write-rollback") { path ->
            var cancelOnWrite: Job? = null
            val fixture = WatchtowerFileBackedFixture(
                file = path.resolve("vault.db").toFile(),
                parent = this,
                workerDispatcher = dispatcher,
                dbDispatcher = dispatcher,
                afterThreatWrite = { cancelOnWrite?.cancel() },
            )
            try {
                fixture.seed(logins = 65)
                val worker = fixture.start(listOf(processor))
                advanceUntilIdle()
                val queries = fixture.database().watchtowerThreatQueries
                val previous = queries.getThreats().executeAsList()
                assertEquals(65, previous.size)

                cancelOnWrite = worker
                version.value = "2"
                advanceUntilIdle()
                assertTrue(worker.isCancelled)
                assertEquals(previous, queries.getThreats().executeAsList())
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `reset rejects writes from the previous scan generation and schedules a new scan`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val processor = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
        withTempDirectory("watchtower-reset") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 1)
                fixture.start(listOf(processor))
                advanceUntilIdle()
                val db = fixture.database()
                val types = listOf(processor.type)
                val storage = WatchtowerScanStorage(db, fixture.manager, dispatcher, types, fixture.resetState)
                val generation = fixture.resetState.generation.value
                val rows = db.watchtowerThreatQueries.getScanRows(listOf("login-0"), types)
                val original = rows.executeAsOne()

                ResetAllWatchtowerAlertImpl(fixture.manager, fixture.resetState)().bind()
                assertTrue(rows.executeAsList().isEmpty())
                assertFalse(storage.writeBatches(listOf(Unit), generation) { error("A pre-reset write was accepted") })
                advanceUntilIdle()
                assertEquals(original, rows.executeAsOne())
            } finally {
                fixture.close()
            }
        }
    }
}

private fun wholeVaultAlerts(version: MutableStateFlow<String>) = object : WatchtowerClientTyped {
    override val type = DWatchtowerAlertType.BROAD_URIS.value
    override val mode = WatchtowerClientMode.ALL
    override fun version() = version

    override suspend fun process(ciphers: List<DSecret>) = ciphers.map { cipher ->
        WatchtowerClientResult(value = cipher.id, threat = true, cipher = cipher)
    }
}
