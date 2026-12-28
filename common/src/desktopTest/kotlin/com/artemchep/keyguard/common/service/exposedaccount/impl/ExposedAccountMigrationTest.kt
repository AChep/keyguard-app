package com.artemchep.keyguard.common.service.exposedaccount.impl

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.service.database.DatabaseSqlHelper
import com.artemchep.keyguard.common.service.database.DatabaseSqlManager
import com.artemchep.keyguard.common.service.database.exposed.ExposedDatabaseManagerImpl
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.impl.GenerateMasterHashUseCaseImpl
import com.artemchep.keyguard.common.usecase.impl.GenerateMasterKeyUseCaseImpl
import com.artemchep.keyguard.common.usecase.impl.GenerateMasterSaltUseCaseImpl
import com.artemchep.keyguard.core.store.DatabaseSqlManagerInFileJvm
import com.artemchep.keyguard.dataexposed.DatabaseExposed
import com.artemchep.keyguard.test.RecordingLogRepository
import com.artemchep.keyguard.test.TestCryptoGenerator
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The migration that stopped mirroring account emails and server hosts.
 */
@Suppress("FunctionNaming")
class ExposedAccountMigrationTest {
    @Test
    fun `migration keeps names and entry ids, and drops emails and hosts`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        driver.createVersion6Schema()

        var callbackColumns: List<String>? = null
        DatabaseExposed.Schema.migrate(
            driver = driver,
            oldVersion = 6,
            newVersion = ACCOUNT_NAME_ONLY_SCHEMA_VERSION,
            // The exposed database manager vacuums after this callback. It has
            // to fire once the email and host columns are already gone.
            AfterVersion(6) {
                callbackColumns = it.accountColumns()
            },
        )

        assertEquals(listOf("accountId", "name"), callbackColumns)
        assertEquals(listOf("accountId", "name"), driver.accountColumns())
        assertEquals(
            listOf("a:Personal", "b:"),
            driver.strings("SELECT accountId || ':' || name FROM account ORDER BY accountId"),
        )
        assertEquals(
            listOf("a:entry-a", "b:entry-b"),
            driver.strings(
                "SELECT accountId || ':' || entryId FROM credentialExchangeExportEntry ORDER BY accountId",
            ),
        )
    }

    @Test
    fun `an encrypted database still opens after the post-migration vacuum`() = runTest {
        withTempDirectory("keyguard-exposed-migration-test") { dir ->
            val file = dir.toFile().resolve("exposed.db")
            val key = ByteArray(32) { it.toByte() }
            val open = {
                JdbcSqliteDriver(
                    url = "jdbc:sqlite:file:${file.absolutePath}",
                    properties = SQLiteMCSqlCipherConfig.getDefault()
                        .withRawUnsaltedKey(key)
                        .build()
                        .toProperties(),
                )
            }

            open().use { driver ->
                driver.createFullVersion6Database()
            }

            upgradeWithDatabaseManager(file, key)

            open().use { driver ->
                assertEquals(listOf("accountId", "name"), driver.accountColumns())
                // The dropped emails and hosts would stay readable in the free pages.
                assertEquals(
                    listOf("0"),
                    driver.strings("SELECT freelist_count FROM pragma_freelist_count"),
                )
                assertEquals(
                    (1..VERSION_6_ACCOUNT_COUNT).map { "$it:Account $it" },
                    driver.strings("SELECT accountId || ':' || name FROM account ORDER BY CAST(accountId AS INTEGER)"),
                )
            }
        }
    }

    private suspend fun upgradeWithDatabaseManager(
        file: File,
        key: ByteArray,
    ) {
        val logRepository = RecordingLogRepository()
        val cryptoGenerator = TestCryptoGenerator()
        val settingsRepository = SettingsRepositoryImpl(
            store = JsonKeyValueStore(),
            json = Json,
            base64Service = Base64ServiceImpl(),
        )
        settingsRepository.setExposedDatabaseKey(key).bind()
        val sqlManager = DriverCapturingSqlManager(DatabaseSqlManagerInFileJvm(io(file)))

        ExposedDatabaseManagerImpl(
            logRepository = logRepository,
            cryptoGenerator = cryptoGenerator,
            settingsRepository = settingsRepository,
            generateMasterKeyUseCase = GenerateMasterKeyUseCaseImpl(logRepository, cryptoGenerator),
            generateMasterHashUseCase = GenerateMasterHashUseCaseImpl(logRepository, cryptoGenerator),
            generateMasterSaltUseCase = GenerateMasterSaltUseCaseImpl(cryptoGenerator),
            json = Json,
            sqlManager = sqlManager,
        ).get().bind()
        sqlManager.driver.close()
    }
}

/** Keeps the driver of the database it creates, so that the test can close the file. */
private class DriverCapturingSqlManager(
    private val delegate: DatabaseSqlManager<DatabaseExposed>,
) : DatabaseSqlManager<DatabaseExposed> {
    lateinit var driver: SqlDriver
        private set

    override fun create(
        masterKey: MasterKey,
        databaseFactory: (SqlDriver) -> DatabaseExposed,
        databaseSchema: SqlSchema<QueryResult.Value<Unit>>,
        vararg callbacks: AfterVersion,
    ): IO<DatabaseSqlHelper<DatabaseExposed>> = delegate
        .create(masterKey, databaseFactory, databaseSchema, *callbacks)
        .map { helper -> helper.also { driver = it.driver } }
}

/**
 * The version after the account migration. Later migrations touch tables
 * that the version 6 fixture below does not create.
 */
private const val ACCOUNT_NAME_ONLY_SCHEMA_VERSION = 7L

/** Enough accounts to leave free pages behind when their table is dropped. */
private const val VERSION_6_ACCOUNT_COUNT = 1000

/**
 * The two tables the migration touches, as version 6 of the schema had them.
 */
private fun SqlDriver.createVersion6Schema() {
    sql(
        """
        CREATE TABLE account (
          accountId TEXT NOT NULL PRIMARY KEY,
          name TEXT NOT NULL,
          email TEXT NOT NULL,
          host TEXT NOT NULL
        )
        """.trimIndent(),
    )
    sql(
        """
        CREATE TABLE credentialExchangeExportEntry (
          accountId TEXT NOT NULL PRIMARY KEY,
          entryId TEXT NOT NULL
        )
        """.trimIndent(),
    )
    sql("INSERT INTO account VALUES ('a', 'Personal', 'alice@example.com', 'vault.example.com')")
    sql("INSERT INTO account VALUES ('b', '', 'bob@example.com', 'Bob.kdbx')")
    sql("INSERT INTO credentialExchangeExportEntry VALUES ('a', 'entry-a')")
    sql("INSERT INTO credentialExchangeExportEntry VALUES ('b', 'entry-b')")
}

/**
 * All the tables of version 6, so that the database can be upgraded to the latest version.
 */
private fun SqlDriver.createFullVersion6Database() {
    // The only table of version 1: every other one comes from a migration.
    sql(
        """
        CREATE TABLE urlBlock (
          id INTEGER PRIMARY KEY,
          name TEXT NOT NULL,
          description TEXT NOT NULL,
          uri TEXT NOT NULL,
          mode TEXT NOT NULL,
          createdAt INTEGER NOT NULL,
          enabled INTEGER NOT NULL
        )
        """.trimIndent(),
    )
    DatabaseExposed.Schema.migrate(
        driver = this,
        oldVersion = 1,
        newVersion = 6,
    )
    sql(
        """
        INSERT INTO account
        WITH RECURSIVE ids(id) AS (
          SELECT 1 UNION ALL SELECT id + 1 FROM ids WHERE id < $VERSION_6_ACCOUNT_COUNT
        )
        SELECT id, 'Account ' || id, 'user-' || id || '@example.com', 'vault-' || id || '.example.com'
        FROM ids
        """.trimIndent(),
    )
    sql("PRAGMA user_version = 6")
}

private fun SqlDriver.accountColumns() = strings("SELECT name FROM pragma_table_info('account')")

private fun SqlDriver.sql(sql: String) = execute(null, sql, 0).value

private fun SqlDriver.strings(sql: String): List<String> = executeQuery(
    null,
    sql,
    { cursor ->
        QueryResult.Value(
            buildList {
                while (cursor.next().value) add(requireNotNull(cursor.getString(0)))
            },
        )
    },
    0,
).value
