package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.usecase.GetCipherSnapshots
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherExpiringCheckImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ResetAllWatchtowerAlertImpl
import com.artemchep.keyguard.provider.keyguard.crypto.NativeP2pCrypto
import com.artemchep.keyguard.provider.nativeaccount.durability.undoMigrationsAfter35
import com.artemchep.keyguard.test.TestGetCheckPinPasswords
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchtowerFileBackedRecoveryTest {
    /** Reconstruct the on-disk schema of version 35 before reopening the vault. */
    private suspend fun WatchtowerFileBackedFixture.prepareVersion35() {
        database().transaction {
            sqlDriver.undoMigrationsAfter35()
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
                queries.insertIfMissing(
                    value = "login-0",
                    threat = true,
                    cipherId = "login-0",
                    type = processor.type,
                    reportedAt = WATCHTOWER_TEST_DAY,
                    version = "legacy",
                    syncToken = null,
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
    fun `an edit after a complete scan only reads reports for the changed cipher`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val processor = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
        withTempDirectory("watchtower-incremental") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 300)
                fixture.start(listOf(processor, WatchtowerExpiring(CipherExpiringCheckImpl())))
                advanceUntilIdle()
                val initialReads = fixture.pendingSelects
                assertEquals(2, initialReads)

                fixture.rename("login-1", "Edited")
                advanceUntilIdle()

                assertEquals(1, fixture.pendingSelects - initialReads)
                val rows = fixture.database().watchtowerThreatQueries
                    .getScanRows(listOf("login-0", "login-1"), listOf(processor.type))
                    .executeAsList()
                assertEquals(
                    mapOf("login-0" to 0L, "login-1" to 1L),
                    rows.associate { it.cipherId to it.cipherDataRevCounter },
                )
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `reordering existing keys skips them while a newly inserted key still gets checked`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val processor = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
        withTempDirectory("watchtower-reordered") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 300)
                val snapshots = fixture.snapshots().first()
                val input = MutableStateFlow(snapshots.drop(1))
                val source = object : GetCipherSnapshots {
                    override fun invoke() = input
                }
                fixture.start(listOf(processor), source)
                advanceUntilIdle()
                val reads = fixture.pendingSelects
                val writes = fixture.writeStatements

                input.value = input.value.reversed()
                advanceUntilIdle()
                assertEquals(reads, fixture.pendingSelects)

                input.value = snapshots
                advanceUntilIdle()
                assertEquals(reads + 1, fixture.pendingSelects)
                assertEquals(writes + 1, fixture.writeStatements)
                val alerts = fixture.database().watchtowerThreatQueries.getThreats().executeAsList()
                assertEquals(snapshots.size, alerts.size)

                input.value = snapshots.drop(1)
                advanceUntilIdle()
                assertEquals(reads + 1, fixture.pendingSelects)
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `a stronger password clears the old report and a later weak password alerts again`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val strength = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
        withTempDirectory("watchtower-strength") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 1)
                fixture.start(listOf(strength))
                advanceUntilIdle()
                val queries = fixture.database().watchtowerThreatQueries
                val weak = watchtowerLogin(0)
                val id = weak.cipherId
                assertEquals(id, queries.getThreats().executeAsOne().cipherId)
                queries.markAsRead(id)
                val strong = BitwardenCipher.Login.PasswordStrength("better-password", 1_000_000L, 1L)
                val updated = weak.login!!.copy(password = strong.password, passwordStrength = strong)
                fixture.edit(weak.copy(login = updated))
                advanceUntilIdle()
                assertTrue(queries.getScanRows(listOf(id), listOf(strength.type)).executeAsList().isEmpty())

                fixture.edit(weak)
                advanceUntilIdle()
                val alert = queries.getThreats().executeAsOne()
                assertEquals(id, alert.cipherId)
                assertFalse(alert.read)
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `a temporarily unavailable strength score preserves the read alert at the same revision`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val strength = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
        withTempDirectory("watchtower-no-score") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 1)
                val worker = fixture.start(listOf(strength))
                advanceUntilIdle()
                worker.cancelAndJoin()
                val snapshot = fixture.snapshots().first().single()
                val queries = fixture.database().watchtowerThreatQueries
                queries.markAsRead(snapshot.cipher.id)
                val alert = queries.getThreats().executeAsOne()
                assertTrue(alert.read)

                val login = checkNotNull(snapshot.cipher.login).copy(passwordStrength = null)
                val unscored = snapshot.copy(cipher = snapshot.cipher.copy(login = login))
                val source = object : GetCipherSnapshots {
                    override fun invoke() = flowOf(listOf(unscored))
                }
                fixture.start(listOf(strength), source)
                advanceUntilIdle()
                assertEquals(alert, queries.getThreats().executeAsOne())
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `a version refresh reads just that check and coalesces with a concurrent edit`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val strength = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
        val version = MutableStateFlow("1")
        val refresh = object : WatchtowerClientTyped {
            override val type = DWatchtowerAlertType.UNSECURE_WEBSITE.value
            override fun version() = version
            override suspend fun process(ciphers: List<DSecret>) = ciphers.map {
                WatchtowerClientResult(threat = version.value == "2", cipher = it)
            }
        }
        withTempDirectory("watchtower-refresh") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 300)
                fixture.start(listOf(strength, refresh))
                advanceUntilIdle()
                val initialReads = fixture.pendingSelects
                val queries = fixture.database().watchtowerThreatQueries

                version.value = "2"
                advanceUntilIdle()
                assertEquals(1, fixture.pendingSelects - initialReads)
                assertEquals(
                    mapOf(strength.type to 300, refresh.type to 300),
                    queries.getThreats().executeAsList().groupingBy { it.type }.eachCount(),
                )

                version.value = "3"
                fixture.rename("login-1", "Edited")
                advanceUntilIdle()
                assertEquals(
                    mapOf(strength.type to 300),
                    queries.getThreats().executeAsList().groupingBy { it.type }.eachCount(),
                )
                val ids = listOf("login-0", "login-1", "login-2")
                val refreshed = queries.getScanRows(ids, listOf(refresh.type)).executeAsList()
                assertEquals(ids.associateWith { "3" }, refreshed.associate { it.cipherId to it.version })
                val stable = queries.getScanRows(ids, listOf(strength.type)).executeAsList()
                assertEquals(
                    mapOf("login-0" to 0L, "login-1" to 1L, "login-2" to 0L),
                    stable.associate { it.cipherId to it.cipherDataRevCounter },
                )
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `recreating a deleted cipher within the debounce interval restores its reports`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val whole = wholeVaultAlerts(MutableStateFlow("1"))
        val item = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
        withTempDirectory("watchtower-recreated") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 1)
                fixture.start(listOf(whole, item))
                advanceUntilIdle()
                val queries = fixture.database().watchtowerThreatQueries
                val rows = queries.getScanRows(listOf("login-0"), listOf(whole.type, item.type))
                val before = rows.executeAsList()
                assertEquals(2, before.size)

                fixture.delete("login-0")
                runCurrent()
                assertTrue(rows.executeAsList().isEmpty())
                // The loader has seen the deletion but the scan has not run yet.
                // A new cipher can have the same ID and revision as the old one.
                fixture.edit(watchtowerLogin(0).copy(name = "Recreated"))
                advanceUntilIdle()

                assertEquals(before.toSet(), rows.executeAsList().toSet())
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `reverting a version during an item scan rechecks the partially written batches`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val version = MutableStateFlow("1")
        var batches = 0
        val processor = object : WatchtowerClientTyped {
            override val type = DWatchtowerAlertType.UNSECURE_WEBSITE.value
            override fun version() = version
            override suspend fun process(ciphers: List<DSecret>): List<WatchtowerClientResult> {
                if (version.value == "2" && ++batches == 2) awaitCancellation()
                return ciphers.map { WatchtowerClientResult(threat = version.value == "2", cipher = it) }
            }
        }
        withTempDirectory("watchtower-cancel-item-version") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 129)
                fixture.start(listOf(processor))
                advanceUntilIdle()

                version.value = "2"
                advanceUntilIdle()
                val queries = fixture.database().watchtowerThreatQueries
                assertEquals(2, batches)
                assertTrue(queries.getThreats().executeAsList().isNotEmpty())

                version.value = "1"
                advanceUntilIdle()
                assertTrue(queries.getThreats().executeAsList().isEmpty())
                val ids = List(129) { "login-$it" }
                val rows = queries.getScanRows(ids, listOf(processor.type)).executeAsList()
                assertEquals(ids.size, rows.count { it.version == "1" })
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
                val storage = WatchtowerScanStorage(
                    db,
                    fixture.manager,
                    dispatcher,
                    types,
                    fixture.resetState,
                    NativeP2pCrypto(NativeCryptoGenerator()),
                )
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
