package com.artemchep.keyguard.datadownload

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.service.database.InstantToLongAdapter
import com.artemchep.keyguard.provider.keyguard.sync.assertMigratesToSchema
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * The download journal. Versions 1 and 2 of the file were created by Room,
 * the SQLDelight schema migrates them in place.
 */
class DownloadDatabaseTest {
    @Test
    fun `migration from Room gives the journal the table the schema declares`() =
        roomVersions.forEach { (version, createRoomVersion) ->
            assertMigratesToSchema(
                table = "downloadInfo",
                version = version,
                createEarlier = createRoomVersion,
                later = (version + 1 until DatabaseDownload.Schema.version).toList(),
                schema = DatabaseDownload.Schema,
            )
        }

    @Test
    fun `migration from Room keeps every row and drops the Room tables`() =
        roomVersions.forEach { (version, createRoomVersion) ->
            openDriver().use { driver ->
                createRoomVersion(driver)
                insertRoomRows(driver)
                DatabaseDownload.Schema.migrate(driver, version, DatabaseDownload.Schema.version)

                assertEquals(listOf("downloadInfo"), tables(driver))
                assertRoomRows(createDatabase(driver))
            }
        }

    @Test
    fun `upsert replaces the row with the same id`() {
        openDriver().use { driver ->
            DatabaseDownload.Schema.create(driver)
            val queries = createDatabase(driver).downloadInfoQueries
            queries.upsert(row(id = "a", url = "https://example.com/1"))
            queries.upsert(row(id = "a", url = "https://example.com/2"))

            val rows = queries.getAll().executeAsList()
            assertEquals(listOf("https://example.com/2"), rows.map { it.url })
        }
    }

    @Test
    fun `tag queries match an item with no remote id`() {
        openDriver().use { driver ->
            DatabaseDownload.Schema.create(driver)
            val queries = createDatabase(driver).downloadInfoQueries
            queries.upsert(row(id = "local", remoteCipherId = null))
            queries.upsert(row(id = "remote", remoteCipherId = "remote-cipher"))

            val local = queries
                .getByTag(localCipherId = "cipher", remoteCipherId = null, attachmentId = "attachment")
                .executeAsOneOrNull()
            assertEquals("local", local?.id)
            val remote = queries
                .getByTag(localCipherId = "cipher", remoteCipherId = "remote-cipher", attachmentId = "attachment")
                .executeAsOneOrNull()
            assertEquals("remote", remote?.id)

            queries.deleteByTag(localCipherId = "cipher", remoteCipherId = null, attachmentId = "attachment")
            assertEquals(listOf("remote"), queries.getAll().executeAsList().map { it.id })
        }
    }

    @Test
    fun `tag queries handle the duplicate rows Room wrote for an item with no remote id`() {
        openDriver().use { driver ->
            createRoomVersion2(driver)
            listOf("old" to 1000, "new" to 3000, "middle" to 2000).forEach { (id, revisionDate) ->
                execute(
                    driver,
                    "INSERT INTO DownloadInfoEntity VALUES " +
                        "('$id', 'cipher', NULL, 'attachment', 'https://example.com', 0, " +
                        "'file.txt', 1000, $revisionDate, NULL, NULL, NULL, NULL)",
                )
            }
            DatabaseDownload.Schema.migrate(driver, 2, DatabaseDownload.Schema.version)
            val queries = createDatabase(driver).downloadInfoQueries

            val latest = queries
                .getByTag(localCipherId = "cipher", remoteCipherId = null, attachmentId = "attachment")
                .executeAsOneOrNull()
            assertEquals("new", latest?.id)

            queries.deleteByTag(localCipherId = "cipher", remoteCipherId = null, attachmentId = "attachment")
            assertEquals(emptyList(), queries.getAll().executeAsList())
        }
    }
}

/** The DDL Room generated for the journal, the same in versions 1 and 2. */
private const val ROOM_DOWNLOAD_INFO_TABLE =
    "CREATE TABLE IF NOT EXISTS `DownloadInfoEntity` (`id` TEXT NOT NULL, " +
        "`localCipherId` TEXT NOT NULL, `remoteCipherId` TEXT, `attachmentId` TEXT NOT NULL, " +
        "`url` TEXT NOT NULL, `urlIsOneTime` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
        "`createdDate` INTEGER NOT NULL, `revisionDate` INTEGER NOT NULL, " +
        "`encryptionKeyBase64` TEXT, `code` INTEGER, `attempt` INTEGER, `message` TEXT, " +
        "PRIMARY KEY(`id`))"

private const val ROOM_MASTER_TABLE =
    "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"

/** The versions Room created, and how to make a file of each. */
private val roomVersions = listOf(
    1L to ::createRoomVersion1,
    2L to ::createRoomVersion2,
)

private fun createDatabase(driver: JdbcSqliteDriver) = DatabaseDownload(
    driver = driver,
    downloadInfoAdapter = DownloadInfo.Adapter(
        createdDateAdapter = InstantToLongAdapter,
        revisionDateAdapter = InstantToLongAdapter,
    ),
)

private fun row(
    id: String,
    remoteCipherId: String? = null,
    url: String = "https://example.com",
) = DownloadInfo(
    id = id,
    localCipherId = "cipher",
    remoteCipherId = remoteCipherId,
    attachmentId = "attachment",
    url = url,
    urlIsOneTime = false,
    name = "file.txt",
    createdDate = Instant.fromEpochMilliseconds(1_000L),
    revisionDate = Instant.fromEpochMilliseconds(2_000L),
    encryptionKeyBase64 = null,
    code = null,
    attempt = null,
    message = null,
)

/** The file as Room version 1 created it: the journal only. */
private fun createRoomVersion1(driver: JdbcSqliteDriver) {
    execute(driver, ROOM_DOWNLOAD_INFO_TABLE)
    execute(driver, ROOM_MASTER_TABLE)
}

/** The file as Room version 2 created it: the journal and the unused generator history. */
private fun createRoomVersion2(driver: JdbcSqliteDriver) {
    execute(driver, ROOM_DOWNLOAD_INFO_TABLE)
    execute(
        driver,
        "CREATE TABLE IF NOT EXISTS `GeneratorEntity` (`id` TEXT NOT NULL, `value` TEXT NOT NULL, " +
            "`createdDate` INTEGER NOT NULL, `isPassword` INTEGER NOT NULL, " +
            "`isUsername` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    )
    execute(driver, ROOM_MASTER_TABLE)
}

private fun insertRoomRows(driver: JdbcSqliteDriver) {
    execute(
        driver,
        "INSERT INTO DownloadInfoEntity VALUES " +
            "('ok', 'cipher', 'remote-cipher', 'attachment', 'https://example.com/ok', 1, " +
            "'ok.txt', 1000, 2000, 'key', NULL, NULL, NULL)",
    )
    execute(
        driver,
        "INSERT INTO DownloadInfoEntity VALUES " +
            "('failed', 'cipher', NULL, 'attachment', 'https://example.com/failed', 0, " +
            "'failed.txt', 3000, 4000, NULL, 404, 2, 'Not found')",
    )
}

private fun assertRoomRows(database: DatabaseDownload) {
    val rows = database.downloadInfoQueries
        .getAll()
        .executeAsList()
        .associateBy { it.id }
    assertEquals(setOf("ok", "failed"), rows.keys)

    val ok = rows.getValue("ok")
    assertEquals("remote-cipher", ok.remoteCipherId)
    assertEquals(true, ok.urlIsOneTime)
    assertEquals(Instant.fromEpochMilliseconds(1000L), ok.createdDate)
    assertEquals(Instant.fromEpochMilliseconds(2000L), ok.revisionDate)
    assertEquals("key", ok.encryptionKeyBase64)
    assertNull(ok.code)

    val failed = rows.getValue("failed")
    assertNull(failed.remoteCipherId)
    assertEquals(false, failed.urlIsOneTime)
    assertEquals(404L, failed.code)
    assertEquals(2L, failed.attempt)
    assertEquals("Not found", failed.message)
}

private fun tables(driver: JdbcSqliteDriver): List<String> = driver.executeQuery(
    identifier = null,
    sql = "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name",
    mapper = { cursor ->
        val names = mutableListOf<String>()
        while (cursor.next().value) {
            names += cursor.getString(0)!!
        }
        QueryResult.Value(names)
    },
    parameters = 0,
).value

private fun execute(driver: JdbcSqliteDriver, sql: String) {
    driver.execute(identifier = null, sql = sql, parameters = 0)
}
