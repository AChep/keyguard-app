package com.artemchep.keyguard.provider.nativeaccount.history

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.time.TimeSource

/**
 * TEST ONLY: a database driver that counts the full loads of a native account's statements: the
 * one query that reads every row of `nativeStatement` of an account (`getByAccountId`), which
 * only `NativeAccountStore.loadStatements` runs; the reads of one device's `nativePeer` row
 * (`getByDeviceId`); and the reads of the persons of many (`getPersonsOf`). Everything else goes
 * through as it is.
 */
internal class CountingDriver(private val inner: SqlDriver) : SqlDriver by inner {
    /** The full loads of the statements so far. */
    val statementLoads = AtomicLong()
    val blobListings = AtomicLong()
    val intakeBalanceReads = AtomicLong()

    /** The reads of one device's `nativePeer` row so far. */
    val peerReads = AtomicLong()

    /**
     * The point reads of one statement's row by its id so far (`getByStatementId`, `getBytes`):
     * what a store that took a snapshot reads where a load would have decoded the statement.
     */
    val statementLookups = AtomicLong()

    /** Of [statementLookups], the reads of a statement's object (`getByStatementId`), not of bytes to hand on. */
    val statementObjectReads = AtomicLong()

    /** The reads of the bytes of many statements at once so far (`getStoredBytesOf`, `getCopiedBytesOf`). */
    val statementBulkReads = AtomicLong()

    /** The reads of the persons of many devices' `nativePeer` rows at once so far (`getPersonsOf`). */
    val personChunkReads = AtomicLong()

    /** Of [statementLookups], the reads of one statement's bytes to hand on (`getBytes`), and the bytes they read. */
    val statementByteReads = AtomicLong()
    val statementBytesRead = AtomicLong()

    /** Of [statementLookups], the reads of one statement's size without its bytes (`getSize`). */
    val statementSizeReads = AtomicLong()

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> {
        if (isStatementLoad(sql)) statementLoads.incrementAndGet()
        if ("FROM nativeBlobItem" in sql && "blobId" in sql) blobListings.incrementAndGet()
        if ("FROM nativeIntake" in sql && parameters == 4) intakeBalanceReads.incrementAndGet()
        if (isPeerRead(sql)) peerReads.incrementAndGet()
        if (isStatementLookup(sql)) statementLookups.incrementAndGet()
        if (isStatementLookup(sql) && sql.trimEnd().endsWith("statementId == ?")) statementObjectReads.incrementAndGet()
        if (isStatementBulkRead(sql)) statementBulkReads.incrementAndGet()
        if (isPersonChunkRead(sql)) personChunkReads.incrementAndGet()
        if (isStatementSizeRead(sql)) statementSizeReads.incrementAndGet()
        if (isStatementByteRead(sql)) {
            statementByteReads.incrementAndGet()
            return inner.executeQuery(identifier, sql, { cursor -> mapper(ByteCounting(cursor)) }, parameters, binders)
        }
        return inner.executeQuery(identifier, sql, mapper, parameters, binders)
    }

    private fun isStatementBulkRead(sql: String): Boolean =
        "FROM nativeStatement" in sql && sql.startsWith("SELECT statementId, bytes")

    private fun isStatementSizeRead(sql: String): Boolean =
        sql.trimStart().startsWith("SELECT length(bytes)") && "FROM nativeStatement" in sql

    private fun isStatementByteRead(sql: String): Boolean = sql.trimStart().startsWith("SELECT bytes") &&
        "FROM nativeStatement" in sql &&
        sql.trimEnd().endsWith("state != 'void'")

    /** Adds the bytes of each row read to [statementBytesRead]. */
    private inner class ByteCounting(private val cursor: SqlCursor) : SqlCursor by cursor {
        override fun getBytes(index: Int): ByteArray? =
            cursor.getBytes(index)?.also { statementBytesRead.addAndGet(it.size.toLong()) }
    }

    private fun isStatementLoad(sql: String): Boolean = sql.startsWith("SELECT nativeStatement.") &&
        "FROM nativeStatement" in sql &&
        sql.trimEnd().endsWith("accountId == ?")

    private fun isStatementLookup(sql: String): Boolean = "FROM nativeStatement" in sql &&
        sql.trimEnd().let { it.endsWith("statementId == ?") || it.endsWith("state != 'void'") }

    private fun isPeerRead(sql: String): Boolean = sql.trimStart().startsWith("SELECT") &&
        "FROM nativePeer" in sql &&
        sql.trimEnd().endsWith("deviceId = ?")

    private fun isPersonChunkRead(sql: String): Boolean = sql.trimStart().startsWith("SELECT deviceId, person") &&
        "FROM nativePeer" in sql &&
        "deviceId IN" in sql
}

/** TEST ONLY: a driver of [file] encrypted as the desktop app's vault is, with a fixed key. */
internal fun encryptedHistoryDriver(file: File): JdbcSqliteDriver {
    val cipher = SQLiteMCSqlCipherConfig.getDefault()
        .withRawUnsaltedKey(ByteArray(KEY_SIZE) { it.toByte() })
        .build()
        .toProperties()
    return JdbcSqliteDriver(
        url = "jdbc:sqlite:file:${file.absolutePath}",
        properties = Properties().apply {
            putAll(cipher)
            put("foreign_keys", "true")
        },
    )
}

private const val KEY_SIZE = 32

/**
 * TEST ONLY: [history] taken by [this] device in one transaction, as an arrival of all of it
 * would leave it, but by the store's own writes and without replaying the rules for each
 * statement: every statement recorded held or void as the generator took it
 * (`NativeAccountStore.recordTaken`), the keys a keybox of each seals to the device's person
 * stored, each name record kept, then a rebuild. Nothing is left for the mailbox: an old
 * account's devices met long ago, and its outbox is empty.
 */
private fun SyncDevice.takeHistory(history: NativeHistory) = locked { database ->
    database.transaction {
        val store = NativeAccountStore(database, token.copy(relayStorage = false), primitives)
        val before = store.statements()
        val codec = Statements(primitives)
        val reads = LinkedHashMap<Id, Pair<StatementObject, StatementSignatures?>>()
        val statements = LinkedHashMap(before.statements)
        val void = LinkedHashSet(before.foundVoid)
        history.statements.forEach { finished ->
            val read = checkNotNull((codec.read(finished.bytes) as? Read.Ok)?.value) { "A statement does not read." }
            val statement = finished.statement
            reads[read.id] = read to StatementSignatures(person = true, device = statement is DeviceAdd)
            if (read.id in history.void) void += read.id else statements[read.id] = statement
        }
        val after = StatementsHeld(before.account, before.person, before.device, statements, before.keptBeside, void)
        val taken = StatementsTaken(
            answers = emptyMap(),
            statements = after,
            taken = statements.values.filter { it.id !in before.statements },
            dropped = emptySet(),
            keptBeside = emptyList(),
            foundVoid = void - before.foundVoid,
            waiting = emptyList(),
        )
        check(store.recordTaken(taken, reads, now)) { "$name took nothing of the history." }
        history.nameRecords.forEach { (bytes, _) -> store.storeNameRecord(bytes) }
        NativeAccountRows(database, store, primitives).rebuild(now)
    }
}

/**
 * TEST ONLY: a generated account on disk (`NativeHistoryFixtures`): the host's and the guest's
 * databases and what opens them, kept under [dir]. Each [open] works on copies, so a benchmark
 * may change them.
 */
internal class NativeHistoryFixture(
    val dir: File,
    val manifest: Properties,
) {
    val heldBytes: Long get() = manifest.getProperty("heldBytes").toLong()
    val heldCount: Int get() = manifest.getProperty("heldCount").toInt()
    val signedCount: Int get() = manifest.getProperty("signedCount").toInt()
    val generatedSeconds: Double get() = manifest.getProperty("generatedSeconds").toDouble()
    val takenSeconds: Double get() = manifest.getProperty("takenSeconds").toDouble()

    /** The guest's devices the generator added, which a benchmark makes peers of. */
    val guestDevices: Int get() = manifest.getProperty("guestDevices").toInt()

    /** Every property of the manifest that starts with [prefix], without it. */
    fun section(prefix: String): Map<String, String> = manifest.stringPropertyNames()
        .filter { it.startsWith(prefix) }
        .sorted()
        .associate { it.removePrefix(prefix) to manifest.getProperty(it) }

    /**
     * The host's first device on a copy of its database, in [work]. Its relay storage is off
     * unless [relayStorage]: nothing is written for the mailbox ([setRelayStorage]).
     */
    fun openHost(
        work: File,
        relayStorage: Boolean = false,
    ): SyncDevice = open(work, HOST_DB, "H1", seed = "hostSeed", relayStorage)

    /** The guest's first device on a copy of its database, in [work], as [openHost] opens the host's. */
    fun openGuest(
        work: File,
        relayStorage: Boolean = false,
    ): SyncDevice = open(work, GUEST_DB, "G1", seed = "guestSeed", relayStorage)

    /**
     * The guest's [index]-th device the generator added, on a copy of the guest's database
     * [source], the one kept here by default, whose token names that device and its keys: a peer
     * that holds what the guest holds.
     */
    fun openPeer(
        work: File,
        index: Int,
        source: File = File(dir, GUEST_DB),
        relayStorage: Boolean = false,
    ): SyncDevice {
        val name = "P$index"
        val file = File(work, "$name.sqlite")
        source.copyTo(file, overwrite = true)
        val driver = CountingDriver(encryptedHistoryDriver(file))
        val database = createUploadTestDatabase(driver)
        val guest = tokenOf(database)
        val token = guest.copy(
            device = manifest.getProperty("guestDevice.$index.id"),
            deviceKeys = NativeAccountToken.DeviceKeys.InVault(
                signingSeed = manifest.getProperty("guestDevice.$index.seed"),
                sessionSecret = manifest.getProperty("guestDevice.$index.session"),
            ),
            relayStorage = relayStorage,
        )
        database.accountQueries.insert(accountId = token.id, data = token)
        return device(name, driver, database, token, seed = "guestSeed")
    }

    private fun open(
        work: File,
        db: String,
        name: String,
        seed: String,
        relayStorage: Boolean,
    ): SyncDevice {
        val file = File(work, "$name.sqlite")
        File(dir, db).copyTo(file, overwrite = true)
        val driver = CountingDriver(encryptedHistoryDriver(file))
        val database = createUploadTestDatabase(driver)
        val token = tokenOf(database).copy(relayStorage = relayStorage)
        database.accountQueries.insert(accountId = token.id, data = token)
        return device(name, driver, database, token, seed)
    }

    private fun device(
        name: String,
        driver: CountingDriver,
        database: Database,
        token: NativeAccountToken,
        seed: String,
    ) = SyncDevice(
        name = name,
        driver = driver,
        database = database,
        token = token,
        personSeed = Base64.decode(manifest.getProperty(seed)),
        sealingSecret = Base64.decode(token.sealingSecret),
        blobRoot = kotlin.io.path.createTempDirectory("native-history-blobs-$name"),
    ).also { it.checkArrivals = false }

    private fun tokenOf(database: Database): NativeAccountToken = database.accountQueries.get().executeAsList()
        .mapNotNull { it.data_ as? NativeAccountToken }
        .single()
}

/**
 * TEST ONLY: turns the relay storage of [this] device's account on or off in its database, where
 * the store reads it: on, each statement or entry it takes is written for the mailbox of every
 * device the module says to leave it for (`NativeAccountStore.toLeave`).
 */
internal fun SyncDevice.setRelayStorage(on: Boolean) = locked { database ->
    val token = checkNotNull(database.accountQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_)
        as NativeAccountToken
    database.accountQueries.insert(accountId = accountId, data = token.copy(relayStorage = on))
}

/** TEST ONLY: the full loads of the statements a device's driver counted. */
internal val SyncDevice.statementLoads: Long get() = (driver as CountingDriver).statementLoads.get()

/** TEST ONLY: the point reads of one statement's row a device's driver counted. */
internal val SyncDevice.statementLookups: Long get() = (driver as CountingDriver).statementLookups.get()

/** TEST ONLY: the reads of one statement's object a device's driver counted. */
internal val SyncDevice.statementObjectReads: Long get() = (driver as CountingDriver).statementObjectReads.get()

/** TEST ONLY: the reads of the bytes of many statements at once a device's driver counted. */
internal val SyncDevice.statementBulkReads: Long get() = (driver as CountingDriver).statementBulkReads.get()

/** The reads of one statement's bytes to hand on on [this] device so far (`getBytes`), and the bytes they read. */
internal val SyncDevice.statementByteReads: Long get() = (driver as CountingDriver).statementByteReads.get()
internal val SyncDevice.statementBytesRead: Long get() = (driver as CountingDriver).statementBytesRead.get()
internal val SyncDevice.statementSizeReads: Long get() = (driver as CountingDriver).statementSizeReads.get()

/** TEST ONLY: the reads of one device's `nativePeer` row a device's driver counted. */
internal val SyncDevice.peerReads: Long get() = (driver as CountingDriver).peerReads.get()

/**
 * TEST ONLY: where the generated accounts are kept, and how one is made: by the target bytes of
 * statements its devices hold, and a fingerprint of what made them, so that a build that writes
 * other bytes makes them again.
 */
internal object NativeHistoryFixtures {
    /** Raised whenever the generator signs another history for the same target. */
    private const val GENERATOR_VERSION = 1

    /**
     * Include the schema definition so changing a table or index invalidates cached histories.
     */
    val fingerprint: String by lazy {
        val text = listOf(
            "generator=$GENERATOR_VERSION",
            "schema=${Database.Schema.version}",
            "tables=${schemaText()}",
            "format=$IMPLEMENTED_VERSION",
        ).joinToString("\n")
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).toHexString().take(FINGERPRINT_SIZE)
    }

    /** What the schema creates, as SQLite keeps it: each table's and index's statement, by name. */
    private fun schemaText(): String = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
        Database.Schema.create(driver)
        driver.executeQuery(
            identifier = null,
            sql = "SELECT sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY name",
            mapper = { cursor ->
                val statements = mutableListOf<String>()
                while (cursor.next().value) statements += checkNotNull(cursor.getString(0))
                QueryResult.Value(statements.joinToString("\n"))
            },
            parameters = 0,
        ).value
    }

    /**
     * The account of [targetBytes] kept under [root] as [label], made now if it is not there:
     * the host, a guest invited by the real invitation, and the history signed and taken on both.
     */
    fun obtain(
        root: File,
        label: String,
        targetBytes: Long,
        mix: NativeHistoryMix = NativeHistoryMix(),
        log: (String) -> Unit = ::println,
    ): NativeHistoryFixture {
        val dir = File(root, "$label-$fingerprint")
        val manifest = File(dir, MANIFEST)
        if (manifest.isFile) {
            log("Reusing the account of $label in $dir.")
            return NativeHistoryFixture(dir, Properties().apply { manifest.inputStream().use(::load) })
        }
        val building = File(root, "$label-$fingerprint.building").apply {
            deleteRecursively()
            mkdirs()
        }
        log("Making the account of $label in $building.")
        val properties = build(building, targetBytes, mix, log = log)
        File(building, MANIFEST).outputStream().use { properties.store(it, "native history $label") }
        dir.deleteRecursively()
        check(building.renameTo(dir)) { "Could not move $building to $dir." }
        return NativeHistoryFixture(dir, properties)
    }

    /**
     * Makes the account in [dir]: its host's first device with a seed wrapped under the pairing
     * tests' password, so that it can show a code; a guest invited through flow 2 in memory; the
     * history; and both devices taking it. What reopens them goes in the manifest returned.
     */
    @Suppress("LongMethod") // The two devices, the history, and what the manifest records of them.
    fun build(
        dir: File,
        targetBytes: Long,
        mix: NativeHistoryMix,
        seed: Int = SEED,
        verify: Boolean = false,
        log: (String) -> Unit = ::println,
    ): Properties {
        val hostDriver = encryptedHistoryDriver(File(dir, HOST_DB))
        val account = newTestNativeAccount(
            name = "Host",
            password = PASSWORD_A,
            driver = hostDriver,
            type = AccountType.Shareable,
        )
        val host = SyncDevice(
            name = "H1",
            driver = account.driver,
            database = account.database,
            token = account.token,
            personSeed = account.draft.secrets.personSigningSeed.copyOf(),
            sealingSecret = account.draft.secrets.sealingSecret.copyOf(),
            testAccount = account,
        ).also { it.checkArrivals = false }
        val guest = inviteGuest(host, "G1", driver = encryptedHistoryDriver(File(dir, GUEST_DB)))
        guest.checkArrivals = false

        val started = TimeSource.Monotonic.markNow()
        val history = NativeHistoryGenerator(host, guest, Random(seed), mix, verify, log).generate(targetBytes)
        val generated = started.elapsedNow()
        log("Signed ${history.statements.size} statements in $generated.")
        val taking = TimeSource.Monotonic.markNow()
        host.takeHistory(history)
        guest.takeHistory(history)
        val taken = taking.elapsedNow()
        log("Both devices took them in $taken.")

        val properties = Properties()
        properties["heldBytes"] = history.heldBytes.toString()
        properties["heldCount"] = history.heldCount.toString()
        properties["signedCount"] = history.statements.size.toString()
        properties["voidCount"] = history.void.size.toString()
        properties["generatedSeconds"] = (generated.inWholeMilliseconds / MILLIS).toString()
        properties["takenSeconds"] = (taken.inWholeMilliseconds / MILLIS).toString()
        properties["hostSeed"] = Base64.encode(host.personKeys().signingSeed)
        properties["guestSeed"] = Base64.encode(guest.personKeys().signingSeed)
        properties["guestDevices"] = history.guestDevices.size.toString()
        history.guestDevices.forEachIndexed { index, device ->
            properties["guestDevice.$index.id"] = device.device.toString()
            properties["guestDevice.$index.seed"] = Base64.encode(device.signingSeed)
            properties["guestDevice.$index.session"] = Base64.encode(device.sessionSecret)
        }
        history.tally.forEach { (kind, tally) ->
            properties["kind.$kind"] = "${tally.count} ${tally.bytes}"
        }
        with(history.shape) {
            properties["shape.people"] = people.toString()
            properties["shape.removedPeople"] = removedPeople.toString()
            properties["shape.activeDevices"] = activeDevices.toString()
            properties["shape.removedDevices"] = removedDevices.toString()
            properties["shape.collections"] = collections.toString()
            properties["shape.liveGrants"] = liveGrants.toString()
            properties["shape.keys"] = keys.toString()
        }
        hostDriver.close()
        guest.driver.close()
        return properties
    }

    const val HOST_DB = "host.sqlite"
    const val GUEST_DB = "guest.sqlite"
    private const val MANIFEST = "manifest.properties"
    private const val FINGERPRINT_SIZE = 12
    private const val SEED = 20_261_207
    private const val MILLIS = 1_000.0
}

private const val HOST_DB = NativeHistoryFixtures.HOST_DB
private const val GUEST_DB = NativeHistoryFixtures.GUEST_DB
