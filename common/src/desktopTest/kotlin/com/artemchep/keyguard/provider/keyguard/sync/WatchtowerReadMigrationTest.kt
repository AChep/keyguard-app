package com.artemchep.keyguard.provider.keyguard.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.testCipher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class WatchtowerReadMigrationTest {
    private val described =
        listOf("watchtowerThreat", "watchtowerThreatRead", "watchtowerThreatOwnRead", "watchtowerReadDeferred")

    @Test
    fun `migration 40 creates what the schema declares`() {
        val created = openDriver().use { driver ->
            Database.Schema.create(driver)
            describe(driver)
        }
        val migrated = openDriver().use { driver ->
            createVersion40(driver)
            Database.Schema.migrate(driver, 40, 41)
            describe(driver)
        }
        assertEquals(created, migrated)
    }

    @Test
    fun `migration 40 keeps the read alerts without invalidating their revisions`() {
        openDriver().use { driver ->
            createVersion40(driver)
            val database = createUploadTestDatabase(driver)
            database.insertUploadTestAccount()
            listOf("read", "unread").forEach { id ->
                val cipher = testCipher(
                    localId = id,
                    remoteId = "remote-$id",
                    localRevisionDate = T0,
                    remoteRevisionDate = T0,
                    attachments = emptyList(),
                )
                database.cipherQueries.insert(
                    cipherId = cipher.cipherId,
                    accountId = cipher.accountId,
                    folderId = cipher.folderId,
                    data = cipher,
                    updatedAt = T0,
                )
                val read = if (id == "read") 1 else 0
                driver.execute(
                    identifier = null,
                    sql = "INSERT INTO watchtowerThreat" +
                        "(cipherId, type, value, threat, reportedAt, version, read, cipherDataRevCounter) " +
                        "VALUES ('$id', 3, 'password', 1, 0, '1', $read, 0)",
                    parameters = 0,
                )
            }

            Database.Schema.migrate(driver, 40, 41)

            val threats = database.watchtowerThreatQueries
                .getThreats()
                .executeAsList()
                .associateBy { it.cipherId }
            assertEquals(true, threats.getValue("read").read)
            assertEquals(false, threats.getValue("unread").read)
            assertTrue(threats.values.all { it.reportedAt == Instant.fromEpochMilliseconds(0L) })
            val queries = database.watchtowerThreatQueries
            assertEquals(listOf(0L, 0L), queries.getReportRevisions("1", 3L).executeAsList().map { it.reportRevision })
            val pending = queries.getMissingTokens(10).executeAsList().map { it.cipherId }
            assertEquals(listOf("read", "unread"), pending)
            assertTrue(database.watchtowerThreatReadQueries.getAll().executeAsList().isEmpty())
            assertTrue(database.watchtowerThreatOwnReadQueries.getAll().executeAsList().isEmpty())
        }
    }

    /**
     * The schema of version 40: the current one without the alerts read on linked apps, and
     * with the alerts that had no sync token yet.
     */
    private fun createVersion40(driver: JdbcSqliteDriver) = createWithEarlierTable(
        driver = driver,
        table = "watchtowerThreat",
        "DROP TABLE watchtowerReadDeferred",
        "DROP TABLE watchtowerThreatOwnRead",
        "DROP TABLE watchtowerThreatRead",
        """
            CREATE TABLE watchtowerThreat (
              cipherId TEXT NOT NULL,
              type INTEGER NOT NULL,
              value TEXT,
              threat INTEGER NOT NULL,
              reportedAt INTEGER NOT NULL,
              version TEXT NOT NULL,
              read INTEGER NOT NULL,
              cipherDataRevCounter INTEGER NOT NULL DEFAULT -1,
              PRIMARY KEY (cipherId, type),
              FOREIGN KEY (cipherId) REFERENCES cipher(cipherId) ON DELETE CASCADE
            )
        """.trimIndent(),
        "CREATE INDEX idx_watchtowerThreat_threat_reportedAt ON watchtowerThreat(threat, reportedAt DESC)",
        "CREATE INDEX idx_watchtowerThreat_type_version ON watchtowerThreat(type, version)",
    )

    /** The columns, foreign keys and indexes of each described table. */
    private fun describe(driver: JdbcSqliteDriver): Map<String, List<String>> = described.associateWith { table ->
        describeTable(driver, table)
    }

    private companion object {
        val T0: Instant = Instant.fromEpochMilliseconds(1_000L)
    }
}
