package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.testCipher
import com.artemchep.keyguard.provider.bitwarden.usecase.observeThreats
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class WatchtowerPendingCipherQueriesTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `alert observation emits immediately and reads the latest state after a burst`() = runTest {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val item = cipher(id = "cipher-1")
        db.insertCipher(item, updatedAt = T0)
        val versions = mutableListOf<String?>()
        val read = mutableListOf<Boolean?>()
        val observer = db.watchtowerThreatQueries.observeThreats(StandardTestDispatcher(testScheduler))
            .onEach {
                versions += it.singleOrNull()?.version
                read += it.singleOrNull()?.read
            }
            .launchIn(this)
        try {
            runCurrent()
            assertEquals(listOf<String?>(null), versions)
            repeat(10) { version ->
                db.report(item, threat = true, reportedAt = T1, version = version.toString())
                runCurrent()
            }
            db.watchtowerThreatQueries.markAsRead(item.cipherId)
            advanceUntilIdle()
            assertEquals(listOf(null, "9"), versions)
            assertEquals(listOf(null, true), read)

            db.report(item, threat = false, reportedAt = T2)
            runCurrent()
            assertEquals(listOf(null, "9", null), versions)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun `an unchanged alert keeps its read state and original date across a rescan`() {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val original = cipher(id = "cipher-1")
        db.insertCipher(original, updatedAt = T0)
        db.report(cipher = original, threat = true, reportedAt = T1)
        val queries = db.watchtowerThreatQueries
        queries.markAsRead(original.cipherId)
        val current = queries.getReportRevisions(VERSION, TYPE).executeAsOne()
        val stale = queries.getReportRevisions("2", TYPE).executeAsOne()
        assertEquals(original.cipherId, stale.cipherId)
        assertEquals(0L, current.reportRevision)
        assertEquals(-1L, stale.reportRevision)

        db.report(cipher = original, threat = true, reportedAt = T2, version = "2")

        val alert = queries.getThreats().executeAsOne()
        assertTrue(alert.read)
        assertEquals(T1, alert.reportedAt)
        assertEquals("2", alert.version)
    }

    @Test
    fun `a missing report is inserted even if the scan previously saw a row`() {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val item = cipher(id = "cipher-1")
        db.insertCipher(item, updatedAt = T0)
        db.report(item, threat = true, reportedAt = T1)
        db.watchtowerThreatQueries.deleteAll()

        db.report(item, threat = true, reportedAt = T2, previouslyReported = true)
        val alert = db.watchtowerThreatQueries.getThreats().executeAsOne()
        assertEquals(T2, alert.reportedAt)
        db.report(item, threat = false, reportedAt = T3, previouslyReported = true)
        assertTrue(db.watchtowerThreatQueries.getThreats().executeAsList().isEmpty())
    }

    @Test
    fun `batch cleanup leaves the report of a concurrently edited cipher alone`() {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val first = cipher(id = "cipher-1")
        val second = cipher(id = "cipher-2")
        for (item in listOf(first, second)) {
            db.insertCipher(item, updatedAt = T0)
            db.report(item, threat = true, reportedAt = T1)
        }
        db.insertCipher(second.copy(name = "Updated"), updatedAt = T2)
        val queries = db.watchtowerThreatQueries
        val ids = listOf(first.cipherId, second.cipherId)
        queries.clearInapplicable(TYPE, 0L, ids)
        assertEquals(second.cipherId, queries.getThreats().executeAsOne().cipherId)

        queries.clearInapplicable(TYPE, 1L, ids)
        assertTrue(queries.getThreats().executeAsList().isEmpty())
    }

    @Test
    fun `stale result cannot consume a newer cipher revision`() {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val original = cipher(id = "cipher-1")
        db.insertCipher(original, updatedAt = T0)
        db.report(
            cipher = original,
            cipherDataRevCounter = 0L,
            threat = true,
            reportedAt = T1,
        )

        val ignored = original.copy(
            ignoredAlerts = mapOf(
                BitwardenCipher.IgnoreAlertType.UNSECURE_WEBSITE to BitwardenCipher.IgnoreAlertData(
                    createdAt = T2,
                ),
            ),
        )
        db.insertCipher(ignored, updatedAt = T2)

        db.report(
            cipher = original,
            cipherDataRevCounter = 0L,
            threat = false,
            reportedAt = T3,
        )

        assertEquals(1, db.watchtowerThreatQueries.getThreats().executeAsList().size)
        val saved = db.watchtowerThreatQueries.getScanRows(listOf(ignored.cipherId), listOf(TYPE)).executeAsOne()
        assertEquals(0L, saved.cipherDataRevCounter)
        assertEquals(1L, db.currentDataRevCounter(ignored.cipherId))

        db.report(
            cipher = ignored,
            cipherDataRevCounter = 1L,
            threat = false,
            reportedAt = T3,
        )

        assertTrue(db.watchtowerThreatQueries.getThreats().executeAsList().isEmpty())
        val updated = db.watchtowerThreatQueries.getScanRows(listOf(ignored.cipherId), listOf(TYPE)).executeAsOne()
        assertEquals(1L, updated.cipherDataRevCounter)
    }

    @Test
    fun `counter increments when the incoming timestamp is unchanged or older`() {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val original = cipher(id = "cipher-1")
        db.insertCipher(original, updatedAt = T2)

        db.insertCipher(original.copy(name = "Same timestamp"), updatedAt = T2)
        var stored = db.cipherQueries
            .getByCipherId(original.cipherId)
            .executeAsOne()
        assertEquals("Same timestamp", stored.data_.name)
        assertEquals(T2, stored.updatedAt)
        assertEquals(1L, stored.dataRevCounter)

        db.insertCipher(original.copy(name = "Older timestamp"), updatedAt = T0)
        stored = db.cipherQueries
            .getByCipherId(original.cipherId)
            .executeAsOne()
        assertEquals("Older timestamp", stored.data_.name)
        assertEquals(T0, stored.updatedAt)
        assertEquals(2L, stored.dataRevCounter)
    }

    @Test
    fun `cipher upsert does not overwrite or increment a different account`() {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        db.insertUploadTestAccount("different-account")
        val original = cipher(id = "cipher-1")
        db.insertCipher(original, updatedAt = T0)

        db.cipherQueries.insert(
            cipherId = original.cipherId,
            accountId = "different-account",
            folderId = original.folderId,
            data = original.copy(name = "Wrong account"),
            updatedAt = T2,
        )

        val stored = db.cipherQueries
            .getByCipherId(original.cipherId)
            .executeAsOne()
        assertEquals(original.accountId, stored.accountId)
        assertEquals(original.name, stored.data_.name)
        assertEquals(T0, stored.updatedAt)
        assertEquals(0L, stored.dataRevCounter)
    }

    @Test
    fun `guarded upsert does not create a threat for a missing cipher`() {
        val db = createUploadTestDatabase()
        val missing = cipher(id = "missing")

        db.report(
            cipher = missing,
            cipherDataRevCounter = 0L,
            threat = true,
            reportedAt = T1,
        )

        assertTrue(db.watchtowerThreatQueries.getThreats().executeAsList().isEmpty())
    }

    private fun cipher(id: String) = testCipher(
        localId = id,
        remoteId = "remote-$id",
        localRevisionDate = T0,
        remoteRevisionDate = T0,
        attachments = emptyList(),
    )

    private fun Database.insertCipher(
        cipher: BitwardenCipher,
        updatedAt: Instant,
    ) {
        cipherQueries.insert(
            cipherId = cipher.cipherId,
            accountId = cipher.accountId,
            folderId = cipher.folderId,
            data = cipher,
            updatedAt = updatedAt,
        )
    }

    private fun Database.report(
        cipher: BitwardenCipher,
        cipherDataRevCounter: Long = currentDataRevCounter(cipher.cipherId),
        threat: Boolean,
        reportedAt: Instant,
        version: String = VERSION,
        previouslyReported: Boolean = false,
    ) {
        transaction {
            watchtowerThreatQueries.saveReport(
                key = CipherSnapshotKey(cipher.cipherId, cipherDataRevCounter),
                previouslyReported = previouslyReported,
                value = null,
                threat = threat,
                type = TYPE,
                reportedAt = reportedAt,
                version = version,
            )
        }
    }

    private companion object {
        const val TYPE = 7L
        const val VERSION = "1"
        val T0 = Instant.fromEpochMilliseconds(1_000L)
        val T1 = Instant.fromEpochMilliseconds(2_000L)
        val T2 = Instant.fromEpochMilliseconds(3_000L)
        val T3 = Instant.fromEpochMilliseconds(4_000L)
    }
}

private fun Database.currentDataRevCounter(cipherId: String): Long = cipherQueries
    .getByCipherId(cipherId)
    .executeAsOne()
    .dataRevCounter
