package com.artemchep.keyguard.common.usecase.impl

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.db.SqlSchema
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.service.backup.BackupStatus
import com.artemchep.keyguard.common.service.database.DatabaseSqlHelper
import com.artemchep.keyguard.common.service.database.DatabaseSqlManager
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManagerImpl
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.wordlist.repo.impl.GeneratorWordlistRepositoryImpl
import com.artemchep.keyguard.common.usecase.GetBreaches
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCipherSnapshots
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.GetWriteAccess
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.WatchdogImpl
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.DatabaseSqlManagerInFileJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachGroup
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.testCipher
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherOpenedHistoryImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeCipherNameByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.GetCipherSnapshotsImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyCipherById
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyDatabase
import com.artemchep.keyguard.provider.keyguard.crypto.NativeP2pCrypto
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.time.Instant

internal val WATCHTOWER_TEST_DAY = Instant.parse("2026-01-15T12:00:00Z")
internal val WATCHTOWER_TEST_ACCOUNT = AccountId("watchtower-test-account")

internal class WatchtowerFileBackedFixture(
    file: File,
    parent: CoroutineScope,
    private val workerDispatcher: CoroutineDispatcher,
    private val dbDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val heldWrite: HeldWatchtowerWrite? = null,
    private val afterThreatWrite: (() -> Unit)? = null,
) {
    private val sessionJob = Job(parent.coroutineContext[Job])
    private val session = CoroutineScope(parent.coroutineContext + sessionJob)
    private val fileSqlManager = DatabaseSqlManagerInFileJvm<Database>(io(file))
    private lateinit var driver: WatchtowerTestDriver
    private val logs = object : LogRepository {
        override suspend fun add(tag: String, message: String, level: LogLevel) {
            if (tag == "DatabaseManager" && message == "Adding 'AddCipherOpened' database lock.") {
                heldWrite?.historyQueued?.complete(Unit)
            }
        }
    }
    val manager = VaultDatabaseManagerImpl(
        logRepository = logs,
        json = Json { ignoreUnknownKeys = true },
        masterKey = MasterKey(MasterKdfVersion.V1, ByteArray(32) { it.toByte() }),
        // Virtual-time tests run the same lock and transactions on their test dispatcher.
        mutationDispatcher = dbDispatcher,
        sqlManager = object : DatabaseSqlManager<Database> {
            override fun create(
                masterKey: MasterKey,
                databaseFactory: (SqlDriver) -> Database,
                databaseSchema: SqlSchema<QueryResult.Value<Unit>>,
                vararg callbacks: AfterVersion,
            ): IO<DatabaseSqlHelper<Database>> = fileSqlManager.create(
                masterKey = masterKey,
                databaseFactory = { delegate ->
                    driver = WatchtowerTestDriver(delegate, heldWrite, afterThreatWrite)
                    databaseFactory(driver)
                },
                databaseSchema = databaseSchema,
                callbacks = callbacks,
            )
        },
    )
    private val window = object : WindowCoroutineScope, CoroutineScope by session {}
    val watchdog = WatchdogImpl(logs)
    val snapshots = GetCipherSnapshotsImpl(
        logRepository = logs,
        databaseManager = manager,
        getPasswordStrength = object : GetPasswordStrength {
            // The writer and recovery tests need logins eligible for a strength report.
            override fun invoke(password: String) = io(PasswordStrength(crackTimeSeconds = 1L, version = 1L))
        },
        windowCoroutineScope = window,
        dbDispatcher = dbDispatcher,
        defaultDispatcher = workerDispatcher,
    )
    val wordlists = GeneratorWordlistRepositoryImpl(manager, dbDispatcher)
    val resetState = WatchtowerResetState()

    val writeStatements get() = driver.writeStatements.get()
    val pendingSelects get() = driver.pendingSelects.get()
    val writeBatchSizes get() = driver.writeBatches.map { it.get() }
    val historyWriteAfterBatch get() = driver.historyWriteAfterBatch.get()

    suspend fun awaitFirstWatchtowerWrite() = driver.firstWrite.await()

    suspend fun database() = manager.get().bind()

    val sqlDriver: SqlDriver get() = driver

    val schemaVersion
        get() = driver.executeQuery(
            identifier = null,
            sql = "PRAGMA user_version",
            mapper = { cursor ->
                check(cursor.next().value)
                QueryResult.Value(checkNotNull(cursor.getLong(0)))
            },
            parameters = 0,
        ).value

    suspend fun alerts() = database().watchtowerThreatQueries.getThreats().asFlow().mapToList(dbDispatcher)

    fun alertValue(cipherId: String, type: Long): String? = driver.executeQuery(
        identifier = null,
        sql = "SELECT value FROM watchtowerThreat WHERE cipherId = ? AND type = ? AND threat > 0",
        mapper = { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getString(0) else null) },
        parameters = 2,
    ) {
        bindString(0, cipherId)
        bindLong(1, type)
    }.value

    suspend fun seed(logins: Int, card: BitwardenCipher? = null) {
        val database = database()
        database.transaction {
            database.insertUploadTestAccount(WATCHTOWER_TEST_ACCOUNT.id)
            repeat(logins) { index -> database.insert(watchtowerLogin(index)) }
            card?.let { database.insert(it) }
        }
        wordlists.post("Test wordlist", listOf("one", "two")).bind()
    }

    suspend fun start(
        processors: List<WatchtowerClientTyped>,
        snapshotSource: GetCipherSnapshots = snapshots,
        debounceMs: Long = WATCHTOWER_SCAN_DEBOUNCE_MS,
    ): Job {
        database()
        return WatchtowerClient(
            getBreaches = object : GetBreaches {
                override fun invoke(forceRefresh: Boolean) = io(HibpBreachGroup(emptyList()))
            },
            getCipherSnapshots = snapshotSource,
            databaseManager = manager,
            logRepository = logs,
            syncSupervisor = watchdog,
            resetState = resetState,
            crypto = NativeP2pCrypto(NativeCryptoGenerator()),
            list = processors,
            defaultDispatcher = workerDispatcher,
            dbDispatcher = dbDispatcher,
            controlDispatcher = dbDispatcher,
            debounceMs = debounceMs,
        ).launch(session)
    }

    suspend fun openCipher(index: Int) = AddCipherOpenedHistoryImpl(manager)(
        AddCipherOpenedHistoryRequest(WATCHTOWER_TEST_ACCOUNT.id, "login-$index", WATCHTOWER_TEST_DAY),
    ).bind()

    suspend fun edit(cipher: BitwardenCipher) = manager.mutate("Edit fixture cipher") {
        it.insert(cipher)
    }.bind()

    suspend fun rename(cipherId: String, name: String) {
        val rename = ChangeCipherNameByIdImpl(
            ModifyCipherById(
                ModifyDatabase(
                    db = manager,
                    getCanWrite = object : GetCanWrite {
                        override fun invoke() = flowOf(true)
                    },
                    getWriteAccess = object : GetWriteAccess {
                        override fun invoke() = flowOf(true)
                    },
                    queueSyncById = object : QueueSyncById {
                        override fun invoke(accountId: AccountId) = io(Unit)
                    },
                    markBackupAsDirty = object : MarkBackupAsDirty {
                        override fun invoke() = io(BackupStatus())
                    },
                ),
                testNativeAccountSave(manager),
            ),
        )
        rename(mapOf(cipherId to name)).bind()
    }

    suspend fun delete(cipherId: String) = manager.mutate("Delete fixture cipher") {
        it.cipherQueries.deleteByCipherId(cipherId)
    }.bind()

    suspend fun close() = withContext(NonCancellable) {
        heldWrite?.release()
        sessionJob.cancelAndJoin()
        if (::driver.isInitialized) driver.close()
    }
}

internal fun watchtowerLogin(index: Int) = watchtowerCipher("login-$index").copy(
    type = BitwardenCipher.Type.Login,
    secureNote = null,
    login = BitwardenCipher.Login(password = "fixture-password-$index", uris = emptyList()),
)

internal fun watchtowerCipher(id: String) = testCipher(
    localId = id,
    remoteId = "remote-$id",
    localRevisionDate = WATCHTOWER_TEST_DAY,
    remoteRevisionDate = WATCHTOWER_TEST_DAY,
    attachments = emptyList(),
).copy(accountId = WATCHTOWER_TEST_ACCOUNT.id)

private fun Database.insert(cipher: BitwardenCipher) = cipherQueries.insert(
    cipherId = cipher.cipherId,
    accountId = cipher.accountId,
    folderId = cipher.folderId,
    data = cipher,
    updatedAt = cipher.revisionDate,
)

internal class HeldWatchtowerWrite(val holdAtAlertRead: Boolean = false) {
    val watchtowerReachedSql = CompletableDeferred<Unit>()
    val historyQueued = CompletableDeferred<Unit>()
    private val release = CountDownLatch(1)
    @Volatile
    var timedOut = false
        private set

    fun holdAtFirstStatement() {
        if (watchtowerReachedSql.complete(Unit)) {
            // SQLDelight holds a thread-local JDBC transaction during this call.
            timedOut = !release.await(15, TimeUnit.SECONDS)
        }
    }

    fun release() = release.countDown()
}

private class WatchtowerTestDriver(
    private val delegate: SqlDriver,
    private val heldWrite: HeldWatchtowerWrite?,
    private val afterThreatWrite: (() -> Unit)?,
) : SqlDriver by delegate {
    val writeStatements = AtomicInteger()
    val pendingSelects = AtomicInteger()
    val writeBatches = ConcurrentLinkedQueue<AtomicInteger>()
    val historyWriteAfterBatch = AtomicInteger(-1)
    val firstWrite = CompletableDeferred<Unit>()
    private val batch = ThreadLocal<AtomicInteger?>()

    override fun newTransaction(): QueryResult<Transacter.Transaction> {
        if (delegate.currentTransaction() == null) batch.remove()
        return delegate.newTransaction()
    }

    override fun execute(
        identifier: Int?,
        sql: String,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<Long> {
        val statement = sql.trimStart()
        val watchtowerWrite = statement.startsWith("UPDATE watchtowerThreat", ignoreCase = true) ||
                statement.startsWith("INSERT OR IGNORE INTO watchtowerThreat", ignoreCase = true) ||
                statement.startsWith("DELETE FROM watchtowerThreat", ignoreCase = true)
        if (watchtowerWrite) recordWrite()
        val historyWrite = statement.startsWith("INSERT INTO cipherUsageHistory", ignoreCase = true)
        return delegate.execute(identifier, sql, parameters, binders).also { result ->
            if (watchtowerWrite && result.value > 0L) {
                firstWrite.complete(Unit)
                heldWrite?.holdAtFirstStatement()
                afterThreatWrite?.invoke()
            }
            if (historyWrite && heldWrite != null) {
                historyWriteAfterBatch.compareAndSet(-1, writeBatches.size)
            }
        }
    }

    private fun recordWrite() {
        writeStatements.incrementAndGet()
        val currentBatch = batch.get() ?: AtomicInteger().also {
            if (delegate.currentTransaction() != null) batch.set(it)
            writeBatches.add(it)
        }
        currentBatch.incrementAndGet()
    }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        val query = sql.trimStart()
        if (query.startsWith("SELECT cipherId, type, version, cipherDataRevCounter", ignoreCase = true) ||
            query.startsWith("SELECT cipherId, CASE WHEN version =", ignoreCase = true)
        ) {
            pendingSelects.incrementAndGet()
        }
        return delegate.executeQuery(identifier, sql, mapper, parameters, binders).also {
            if (heldWrite?.holdAtAlertRead == true &&
                sql.trimStart().startsWith("SELECT cipherId, value AS alertValue")
            ) {
                heldWrite.holdAtFirstStatement()
            }
        }
    }
}
