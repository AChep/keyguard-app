package com.artemchep.keyguard.provider.nativeaccount.durability

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import com.artemchep.keyguard.core.store.initializeSchema
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import java.nio.file.Path
import java.sql.SQLException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

internal enum class CrashOperation {
    SAVE,
    SEAL,
    FETCH,
    UPGRADE,
    PASSWORD,
    MAIL,
    DISCARD,
    REMOVAL,
}

internal enum class CrashPoint(val operation: CrashOperation) {
    HISTORY_INSERTED(CrashOperation.SAVE),
    BEFORE_COMMIT(CrashOperation.SAVE),
    AFTER_COMMIT(CrashOperation.SAVE),
    AFTER_RETURN(CrashOperation.SAVE),
    MID_SEAL(CrashOperation.SEAL),
    SEALED_MOVED(CrashOperation.SEAL),
    SEALED_RECORDED(CrashOperation.SEAL),
    FILE_BEFORE_COMMIT(CrashOperation.SEAL),
    FILE_COMMITTED(CrashOperation.SEAL),
    FETCH_BELOW_LIMIT(CrashOperation.FETCH),
    FETCH_ABOVE_LIMIT(CrashOperation.FETCH),
    FETCH_STAGED(CrashOperation.FETCH),
    FETCH_MOVED(CrashOperation.FETCH),
    FETCH_HELD(CrashOperation.FETCH),
    UPGRADE_PARTIAL(CrashOperation.UPGRADE),
    UPGRADE_FULL(CrashOperation.UPGRADE),
    VERSION_WRITTEN(CrashOperation.UPGRADE),
    UPGRADE_COMMITTED(CrashOperation.UPGRADE),
    STAGING_SECOND_ACCOUNT(CrashOperation.PASSWORD),
    BEFORE_FINGERPRINT(CrashOperation.PASSWORD),
    AFTER_FINGERPRINT(CrashOperation.PASSWORD),
    FINGERPRINT_WRITE_REPORTED_FAILURE(CrashOperation.PASSWORD),
    CLEANING_SECOND_ACCOUNT(CrashOperation.PASSWORD),
    INCOMING_ENTRY_INSERTED(CrashOperation.MAIL),
    BEFORE_MAIL_DELETION(CrashOperation.MAIL),
    COPY_BLOB_INSERTED(CrashOperation.MAIL),
    COPY_BLOB_DELETED(CrashOperation.DISCARD),
    DISCARD_COMMITTED(CrashOperation.DISCARD),
    REMOVAL_COMMITTED(CrashOperation.REMOVAL),
    DIRECTORY_DELETED(CrashOperation.REMOVAL),
    ;

    fun reached(event: CrashPoint) {
        if (event != this) return
        println("READY $event")
        System.out.flush()
        // Never return to the transaction. EOF means that the controller itself went away.
        System.`in`.read()
        error("Controller disconnected at $event")
    }
}

/** Executed only by [NativeCrashProcess]. All paths are relative to a disposable test vault. */
internal object NativeCrashWorker {
    @JvmStatic
    fun main(args: Array<String>) {
        val point = CrashPoint.valueOf(args.single())
        val root = Path.of("").toAbsolutePath()
        check(root.fileName.toString().startsWith("native-crash-") && root.resolve("vault.sqlite").toFile().isFile)
        val schema = if (point.operation == CrashOperation.UPGRADE) Version35 else Database.Schema
        NativeCrashProcess(root).open(schema).use { driver ->
            val interrupted = InterruptedDriver(driver, point)
            val database = createUploadTestDatabase(interrupted)
            when (point.operation) {
                CrashOperation.SAVE -> save(database, point)

                CrashOperation.SEAL -> AttachmentWorker(database, root, point).seal()

                CrashOperation.FETCH -> AttachmentWorker(database, root, point).fetch()

                CrashOperation.MAIL -> receiveMail(database, root, point)

                CrashOperation.DISCARD -> discardKeptCopy(database, root, point)

                CrashOperation.REMOVAL -> removeAccount(database, root, point)

                CrashOperation.PASSWORD -> PasswordProfile(root).change(database, point)

                CrashOperation.UPGRADE -> {
                    interrupted.initializeSchema(Database.Schema)
                    point.reached(CrashPoint.UPGRADE_COMMITTED)
                }
            }
        }
        error("Operation completed without reaching $point")
    }

    private fun save(
        database: Database,
        point: CrashPoint,
    ) {
        val accountId = database.accountQueries.getIds().executeAsOne()
        val save = NativeAccountSave(
            db = SerializedTestDatabaseManager(database),
            crypto = testNativeCrypto,
            clock = object : Clock {
                override fun now() = TEST_NOW + 1.minutes
            },
            changed = NativeAccountChanged { point.reached(CrashPoint.AFTER_COMMIT) },
        )
        database.transaction {
            val item = database.cipherQueries.get().executeAsList().single { it.data_.name == "Before" }
            val folder = database.folderQueries.get().executeAsOne()
            val change = NativeSave(
                listOf(
                    NativeChange.Parts(
                        item.cipherId,
                        listOf(
                            NativePartChange.Set("/name", text("After")),
                            NativePartChange.Set("/notes", text("New note")),
                        ),
                    ),
                    NativeChange.Folder(folder.folderId, listOf(NativePartChange.Set("/name", text("Renamed")))),
                ),
            )
            check(save.inTransaction(database, accountId, change) is NativeSaveAnswer.Saved)
            point.reached(CrashPoint.BEFORE_COMMIT)
        }
        point.reached(CrashPoint.AFTER_RETURN)
    }
}

/** Intercept the SQL next to a file move or a history write without changing the app. */
private class InterruptedDriver(
    private val driver: SqlDriver,
    private val point: CrashPoint,
) : SqlDriver by driver {
    private var accountUpdates = 0
    private var pageLimitSet = false

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        val statement = sql.trimStart()
        beforeExecute(statement)
        val result = try {
            driver.execute(identifier, sql, parameters, binders)
        } catch (failure: SQLException) {
            if (pageLimitSet && failure.errorCode == 13) point.reached(CrashPoint.UPGRADE_FULL) // SQLITE_FULL
            throw failure
        }
        afterExecute(statement, result.value)
        return result
    }

    private fun beforeExecute(statement: String) {
        if (statement.startsWith("DELETE FROM nativeCleanup")) point.reached(CrashPoint.DIRECTORY_DELETED)
        if (statement.startsWith("UPDATE account\n") || statement.startsWith("UPDATE account ")) {
            when (++accountUpdates) {
                2 -> point.reached(CrashPoint.STAGING_SECOND_ACCOUNT)
                4 -> point.reached(CrashPoint.CLEANING_SECOND_ACCOUNT)
            }
        }
        if (statement.startsWith("INSERT INTO nativeBlob(")) point.reached(CrashPoint.SEALED_MOVED)
        if (statement.startsWith("UPDATE nativeBlob") && "SET state = 'held'" in statement) {
            point.reached(CrashPoint.FETCH_MOVED)
        }
    }

    private fun afterExecute(
        statement: String,
        affected: Long,
    ) {
        if (affected == 1L && statement.startsWith("INSERT INTO nativeCopyBlob(")) {
            check(driver.currentTransaction() != null)
            point.reached(CrashPoint.COPY_BLOB_INSERTED)
        }
        if (affected == 1L && statement.startsWith("DELETE FROM nativeCopyBlob")) {
            check(driver.currentTransaction() != null)
            point.reached(CrashPoint.COPY_BLOB_DELETED)
        }
        if (statement.startsWith("CREATE TABLE nativeEntry (")) {
            check(driver.currentTransaction() != null)
            point.reached(CrashPoint.UPGRADE_PARTIAL)
            if (point == CrashPoint.UPGRADE_FULL) {
                // Limit this connection inside the real upgrade transaction. Never fill the host disk.
                val pages = driver.firstColumn("PRAGMA page_count").single().toLong()
                check(driver.firstColumn("PRAGMA max_page_count = $pages").single().toLong() == pages)
                pageLimitSet = true
            }
        }
        if (statement.startsWith("PRAGMA user_version =")) {
            check(driver.currentTransaction() != null)
            point.reached(CrashPoint.VERSION_WRITTEN)
        }
        if (statement.startsWith("INSERT INTO nativeEntry(") && affected == 1L) {
            check(driver.currentTransaction() != null)
            point.reached(CrashPoint.HISTORY_INSERTED)
            point.reached(CrashPoint.INCOMING_ENTRY_INSERTED)
        }
    }
}
