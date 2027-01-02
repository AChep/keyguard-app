package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.keyguard.sync.describeTable
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tables of native accounts, and the revision of folder and collection rows. */
class NativeAccountTablesMigrationTest {
    @Test
    fun `fresh and upgraded vaults have the same native tables and upgrade guards`() {
        fun schema(driver: JdbcSqliteDriver): Map<String, List<String>> {
            assertEquals(36, upgradeTriggers(driver).size)
            val tables = rows(driver, "SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'native%'", 1)
            assertEquals(NATIVE_TABLES.toSet(), tables.toSet())
            val required = rows(driver, "SELECT name FROM pragma_table_info('nativeEntry') WHERE [notnull] = 1", 1)
            assertTrue("payloadHash" in required)
            return (NATIVE_TABLES + listOf("folder", "collection", "linkedVault"))
                .associateWith { describeTable(driver, it) }
        }
        val fresh = openDriver().use { driver ->
            Database.Schema.create(driver)
            schema(driver)
        }
        val upgraded = openDriver().use { driver ->
            createVersion38(driver)
            Database.Schema.migrate(driver, 38, 40)
            // The fixture already includes the unrelated changes in migrations 40 and 41.
            Database.Schema.migrate(driver, 42, 44)
            schema(driver)
        }
        assertEquals(fresh, upgraded)
    }

    @Test
    fun `chain indexes track restores and edits in fresh and upgraded vaults`() {
        for (upgrade in listOf(true, false)) {
            openDriver().use { driver ->
                if (upgrade) {
                    createVersion38(driver)
                    Database.Schema.migrate(driver, 38, 39)
                } else {
                    Database.Schema.create(driver)
                }
                checkChains(driver)
                seedChains(driver)
                checkChains(driver)
                // A child can start counting before its parent. A non-counting child
                // and a child of another chain must never hide a counting end.
                execute(driver, "UPDATE nativeEntry SET verdict = 'Counts' WHERE entryId = x'02'")
                checkChains(driver)
                execute(driver, "UPDATE nativeEntry SET verdict = NULL WHERE entryId = x'03'")
                checkChains(driver)
                execute(driver, "BEGIN")
                execute(driver, "UPDATE nativeEntry SET verdict = 'Void' WHERE entryId = x'04'")
                checkChains(driver)
                execute(driver, "ROLLBACK")
                checkChains(driver)
                execute(driver, "DELETE FROM nativeEntry WHERE entryId = x'04'")
                checkChains(driver)
                // A repair can change a link and the verdict together, in either direction.
                execute(driver, "UPDATE nativeEntry SET auth = x'03', verdict = 'Counts' WHERE entryId = x'03'")
                checkChains(driver)
                execute(driver, "UPDATE nativeEntry SET auth = x'01', prev = x'01' WHERE entryId = x'03'")
                checkChains(driver)
                execute(driver, "DELETE FROM account WHERE accountId = 'a'")
                checkChains(driver)
            }
        }
    }

    private fun seedChains(driver: JdbcSqliteDriver) {
        execute(driver, "INSERT INTO account(accountId, data) VALUES ('a', '{}'), ('b', '{}')")
        execute(
            driver,
            """
                INSERT INTO nativeEntry(
                  accountId, entryId, bytes, dev, auth, prev, gen, receivedAt, payloadHash, verdict
                ) VALUES
                  ('a', x'03', x'', x'01', x'01', x'02', x'', 1, x'', 'Counts'),
                  ('a', x'01', x'', x'01', x'01', NULL,  x'', 2, x'', 'Counts'),
                  ('a', x'02', x'', x'01', x'01', x'01', x'', 3, x'', NULL),
                  ('a', x'04', x'', x'01', x'01', x'02', x'', 4, x'', 'Counts'),
                  ('a', x'05', x'', x'01', x'02', x'02', x'', 5, x'', 'Counts'),
                  ('a', x'06', x'', x'02', x'01', x'02', x'', 6, x'', 'Counts'),
                  ('a', x'07', x'', x'01', x'01', x'02', x'', 7, x'', 'Void'),
                  ('b', x'01', x'', x'01', x'01', NULL,  x'', 1, x'', 'Counts')
            """.trimIndent(),
        )
    }

    /** The reference uses the original full scans, independently of the index maintenance. */
    private fun checkChains(driver: JdbcSqliteDriver) {
        val chain = "accountId, hex(dev), hex(auth)"
        assertEquals(
            rows(driver, "SELECT $chain, count(*) FROM nativeEntry GROUP BY accountId, dev, auth ORDER BY 1, 2, 3", 4),
            rows(driver, "SELECT $chain, headers FROM nativeEntryChain ORDER BY 1, 2, 3", 4),
        )
        val ends = """
            SELECT $chain, hex(entryId) FROM nativeEntry e
            WHERE e.verdict = 'Counts' AND e.entryId NOT IN (
                SELECT prev FROM nativeEntry n WHERE n.accountId = e.accountId
                    AND n.dev = e.dev AND n.auth = e.auth AND n.verdict = 'Counts' AND n.prev IS NOT NULL
            )
            ORDER BY 1, 2, 3, 4
        """.trimIndent()
        assertEquals(
            rows(driver, ends, 4),
            rows(driver, "SELECT $chain, hex(entryId) FROM nativeCountingEnd ORDER BY 1, 2, 3, 4", 4),
        )
    }

    @Test
    fun `migration 38 keeps the folders and collections there are, at revision 0`() {
        openDriver().use { driver ->
            createVersion38(driver)
            execute(driver, "INSERT INTO account(accountId, data) VALUES ('a', '{}')")
            execute(driver, "INSERT INTO folder(folderId, accountId, data) VALUES ('f', 'a', 'folder-data')")
            execute(driver, "INSERT INTO collection(collectionId, accountId, data) VALUES ('c', 'a', 'c-data')")
            Database.Schema.migrate(driver, 38, 39)

            assertEquals(
                listOf("f|a|folder-data|0"),
                rows(driver, "SELECT folderId, accountId, data, revision FROM folder", 4),
            )
            assertEquals(
                listOf("c|a|c-data|0"),
                rows(driver, "SELECT collectionId, accountId, data, revision FROM collection", 4),
            )
        }
    }

    @Test
    fun `the tables of a native account go with its account row`() {
        val account = newTestNativeAccount()
        val database = account.database
        assertEquals(1, database.nativeAccountStateQueries.getByAccountId(account.accountId).executeAsList().size)
        database.nativeVaultIconQueries.put(account.accountId, byteArrayOf(1), byteArrayOf(2))
        database.accountQueries.deleteByAccountId(account.accountId)
        assertEquals(emptyList(), database.nativeVaultIconQueries.getByAccountId(account.accountId).executeAsList())
        assertEquals(emptyList(), database.nativeAccountStateQueries.getByAccountId(account.accountId).executeAsList())
        assertEquals(emptyList(), database.nativeStatementQueries.getByAccountId(account.accountId).executeAsList())
    }

    /**
     * The tables under test before migration 38, without native accounts or linked invitations, and with the
     * folders and collections that had no revision yet.
     */
    private fun createVersion38(driver: JdbcSqliteDriver) {
        Database.Schema.create(driver)
        upgradeTriggers(driver).forEach { execute(driver, "DROP TRIGGER $it") }
        execute(driver, "DROP VIEW nativeEntryEnd")
        execute(driver, "DROP TABLE linkedVault")
        NATIVE_TABLES.forEach { execute(driver, "DROP TABLE $it") }
        execute(driver, "DROP TABLE folder")
        execute(
            driver,
            """
                CREATE TABLE folder (
                  folderId TEXT NOT NULL PRIMARY KEY,
                  accountId TEXT NOT NULL,
                  data TEXT NOT NULL,
                  FOREIGN KEY (accountId) REFERENCES account(accountId) ON DELETE CASCADE
                )
            """.trimIndent(),
        )
        execute(driver, "CREATE INDEX idx_folder_accountId ON folder(accountId)")
        execute(driver, "DROP TABLE collection")
        execute(
            driver,
            """
                CREATE TABLE collection (
                  collectionId TEXT NOT NULL PRIMARY KEY,
                  accountId TEXT NOT NULL,
                  data TEXT NOT NULL,
                  FOREIGN KEY (accountId) REFERENCES account(accountId) ON DELETE CASCADE
                )
            """.trimIndent(),
        )
        execute(driver, "CREATE INDEX idx_collection_accountId ON collection(accountId)")
    }

    private fun upgradeTriggers(driver: JdbcSqliteDriver) = rows(
        driver,
        "SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'invalidateUpgrade_%'",
        1,
    )

    private fun execute(
        driver: JdbcSqliteDriver,
        sql: String,
    ) {
        driver.execute(identifier = null, sql = sql, parameters = 0)
    }

    private fun rows(
        driver: JdbcSqliteDriver,
        sql: String,
        columns: Int,
    ): List<String> = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.next().value) {
                rows += (0 until columns).joinToString(separator = "|") { cursor.getString(it).orEmpty() }
            }
            app.cash.sqldelight.db.QueryResult.Value(rows)
        },
        parameters = 0,
    ).value

    private companion object {
        val NATIVE_TABLES = listOf(
            "nativeUpgradeGuard",
            "nativeAccountState",
            "nativeStatement",
            "nativeEntry",
            "nativeEntryChain",
            "nativeCountingEnd",
            "nativeEntryNames",
            "nativeChainTip",
            "nativePayload",
            "nativeKey",
            "nativeName",
            "nativeVaultIcon",
            "nativeBox",
            "nativeBlob",
            "nativeCleanup",
            "nativeView",
            "nativeBlobItem",
            "nativeInbox",
            "nativeInboxWait",
            "nativePeer",
            "nativeAsk",
            "nativeItemConflict",
            "nativeOutbox",
            "nativeIntake",
            "nativeCopy",
            "nativeCopyStatement",
            "nativeCopyBytes",
            "nativeCopyEntry",
            "nativeCopyBlob",
            "nativeCopyRow",
        )
    }
}

/**
 * TEST ONLY: every row of every table of the database of [driver] but those [except], each
 * column quoted as SQL quotes it, the rows of a table sorted: a snapshot that misses no table.
 */
internal fun everyRow(
    driver: SqlDriver,
    except: Set<String> = emptySet(),
): Map<String, List<String>> {
    val tables = strings(
        driver,
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite%' ORDER BY name",
    )
    return tables.filter { it !in except }.associateWith { table ->
        val columns = strings(driver, "SELECT name FROM pragma_table_info('$table') ORDER BY cid")
        val select = columns.joinToString(" || '|' || ") { "quote(\"$it\")" }
        strings(driver, "SELECT $select FROM \"$table\"").sorted()
    }
}

private fun strings(
    driver: SqlDriver,
    sql: String,
): List<String> = driver.executeQuery(
    identifier = null,
    sql = sql,
    mapper = { cursor ->
        val rows = mutableListOf<String>()
        while (cursor.next().value) rows += cursor.getString(0).orEmpty()
        QueryResult.Value(rows)
    },
    parameters = 0,
).value
