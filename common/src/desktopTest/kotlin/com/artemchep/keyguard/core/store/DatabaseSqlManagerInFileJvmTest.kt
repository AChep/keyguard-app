package com.artemchep.keyguard.core.store

import app.cash.sqldelight.db.QueryResult
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.dataexposed.DatabaseExposed
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseSqlManagerInFileJvmTest {
    @Test
    fun `a query waits a minute for a long write`() = withTempDirectory("sql-manager") { directory ->
        val manager = DatabaseSqlManagerInFileJvm<Unit>(io(directory.resolve("database.sqlite").toFile()))
        val helper = runBlocking {
            manager.create(
                masterKey = MasterKey(MasterKdfVersion.V1, ByteArray(32) { it.toByte() }),
                databaseFactory = {},
                databaseSchema = DatabaseExposed.Schema,
            ).bind()
        }
        helper.driver.use { driver ->
            val timeout = driver.executeQuery(
                identifier = null,
                sql = "PRAGMA busy_timeout",
                mapper = { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) },
                parameters = 0,
            ).value
            assertEquals(60_000L, timeout)
        }
    }
}
