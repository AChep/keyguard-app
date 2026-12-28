package com.artemchep.keyguard.provider.nativeaccount.durability

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.keyguard.sync.describeTable
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import kotlin.test.Test
import kotlin.test.assertEquals

/** A new database with the tables of version 35. */
internal object Version35 : SqlSchema<QueryResult.Value<Unit>> by Database.Schema {
    override val version = 35L

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
        Database.Schema.create(driver).value
        driver.undoMigrationsAfter35()
        return QueryResult.Value(Unit)
    }
}

/** Reconstructs the tables of version 35 by undoing the later migrations. */
internal fun SqlDriver.undoMigrationsAfter35() {
    fun sql(statement: String) = execute(null, statement, 0).value
    sql("DROP TABLE watchtowerReadDeferred")
    sql("DROP TABLE watchtowerThreatOwnRead")
    sql("DROP TABLE watchtowerThreatRead")
    sql("DROP INDEX idx_watchtowerThreat_missingToken")
    sql("DROP INDEX idx_watchtowerThreat_syncToken")
    sql("ALTER TABLE watchtowerThreat DROP COLUMN syncToken")
    firstColumn("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'invalidateUpgrade_%'")
        .forEach { sql("DROP TRIGGER $it") }
    sql("DROP VIEW nativeEntryEnd")
    firstColumn("SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'native%'")
        .forEach { sql("DROP TABLE $it") }
    sql("ALTER TABLE attachmentOffline DROP COLUMN nativeBlobId")
    sql("ALTER TABLE folder DROP COLUMN revision")
    sql("ALTER TABLE collection DROP COLUMN revision")
    sql("DROP TABLE editorDraft")
    sql("ALTER TABLE send DROP COLUMN dataRevCounter")
    sql("DROP TABLE entryIcon")
}

class NativeUpgradeCrashTest {
    @Test
    fun `partial native account tables roll back with the earlier migrations`() = exercise(CrashPoint.UPGRADE_PARTIAL)

    @Test
    fun `running out of pages mid upgrade leaves a retryable database`() = exercise(CrashPoint.UPGRADE_FULL)

    @Test
    fun `the version write rolls back with the schema`() = exercise(CrashPoint.VERSION_WRITTEN)

    @Test
    fun `a committed upgrade is complete on the next open`() = exercise(CrashPoint.UPGRADE_COMMITTED)

    private fun exercise(point: CrashPoint) = withCrashProcess {
        val before = open(Version35).use { driver ->
            fun sql(statement: String) = driver.execute(null, statement, 0).value
            sql("INSERT INTO account(accountId, data) VALUES ('a', '{}')")
            sql("INSERT INTO folder(folderId, accountId, data) VALUES ('f', 'a', 'original folder')")
            sql("INSERT INTO collection(collectionId, accountId, data) VALUES ('c', 'a', 'original collection')")
            sql("INSERT INTO cipher(cipherId, accountId, folderId, data) VALUES ('i', 'a', 'f', 'original item')")
            sql("VACUUM")
            driver.schemaSnapshot()
        }
        val current = openDriver().use { driver ->
            Database.Schema.create(driver).value
            driver.schemaSnapshot()
        }
        interrupt(point)
        // A normal open would immediately retry the migration and hide the pre-retry state.
        if (point != CrashPoint.UPGRADE_COMMITTED) {
            open(Version35).use { driver ->
                driver.checkData(Version35.version)
                assertEquals(before, driver.schemaSnapshot())
            }
        }
        repeat(2) {
            open().use { driver ->
                driver.checkData(Database.Schema.version)
                assertEquals(current, driver.schemaSnapshot())
                assertEquals(listOf("0"), driver.firstColumn("SELECT revision FROM folder"))
                assertEquals(listOf("0"), driver.firstColumn("SELECT revision FROM collection"))
            }
        }
    }

    private fun SqlDriver.checkData(version: Long) {
        checkIntegrity()
        assertEquals(listOf(version.toString()), firstColumn("PRAGMA user_version"))
        assertEquals(listOf("original item"), firstColumn("SELECT data FROM cipher WHERE folderId = 'f'"))
        assertEquals(listOf("original folder"), firstColumn("SELECT data FROM folder WHERE folderId = 'f'"))
        assertEquals(listOf("original collection"), firstColumn("SELECT data FROM collection WHERE collectionId = 'c'"))
    }

    private fun SqlDriver.schemaSnapshot(): Map<String, List<String>> {
        val tables = firstColumn("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")
        val triggers = firstColumn("SELECT name FROM sqlite_master WHERE type = 'trigger' ORDER BY name")
        val views = firstColumn("SELECT name FROM sqlite_master WHERE type = 'view' ORDER BY name")
        return tables.associateWith { describeTable(this as JdbcSqliteDriver, it) } +
            mapOf("triggers" to triggers, "views" to views)
    }
}
