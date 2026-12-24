package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.testCipher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class WatchtowerPendingCipherQueriesTest {
    @Test
    fun `an unchanged alert keeps its read state and original date across a rescan`() {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val original = cipher(id = "cipher-1")
        db.insertCipher(original, updatedAt = T0)
        db.report(cipher = original, threat = true, reportedAt = T1)
        db.watchtowerThreatQueries.markAsRead(original.cipherId)

        db.report(cipher = original, threat = true, reportedAt = T2, version = "2")

        val alert = db.watchtowerThreatQueries.getThreats().executeAsOne()
        assertTrue(alert.read)
        assertEquals(T1, alert.reportedAt)
        assertEquals("2", alert.version)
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
    ) {
        watchtowerThreatQueries.upsert(
            value = null,
            threat = threat,
            cipherId = cipher.cipherId,
            type = TYPE,
            reportedAt = reportedAt,
            version = version,
            cipherDataRevCounter = cipherDataRevCounter,
        )
    }

    private fun Database.currentDataRevCounter(cipherId: String): Long = cipherQueries
        .getByCipherId(cipherId)
        .executeAsOne()
        .dataRevCounter

    private companion object {
        const val TYPE = 7L
        const val VERSION = "1"
        val T0 = Instant.fromEpochMilliseconds(1_000L)
        val T1 = Instant.fromEpochMilliseconds(2_000L)
        val T2 = Instant.fromEpochMilliseconds(3_000L)
        val T3 = Instant.fromEpochMilliseconds(4_000L)
    }
}
