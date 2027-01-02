package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.judgeEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.PassChange
import com.artemchep.keyguard.feature.nativeaccount.pass.pass
import com.artemchep.keyguard.feature.nativeaccount.write.ChangeRequest
import com.artemchep.keyguard.feature.nativeaccount.write.CreatedCollection
import com.artemchep.keyguard.feature.nativeaccount.write.EntryWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Finished
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.WriteKey
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlan
import com.artemchep.keyguard.feature.nativeaccount.write.WriteValue
import com.artemchep.keyguard.feature.nativeaccount.write.planChange
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirProvider
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirectory
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadScope
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.crypto.NativeAccountCryptoImpl
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativePersonSigningKey
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountPass
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeClockPass
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStored
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.provider.nativeaccount.save.NativeWorkedOut
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/** TEST ONLY: the cryptography of the native library, as the app binds it. */
internal val testNativeCrypto = NativeAccountCryptoImpl()

/** TEST ONLY: the save of native accounts over [db], at the system's clock. */
internal fun testNativeAccountSave(db: VaultDatabaseManager) = NativeAccountSave(
    db = db,
    crypto = testNativeCrypto,
    clock = Clock.System,
)

/** TEST ONLY: the clock of the tests, 2026-11-18. */
internal val TEST_NOW: Instant = Instant.fromEpochMilliseconds(1_794_960_000_000)

/**
 * TEST ONLY: whether each snapshot of the statements a store takes is compared with a load of its
 * own (`KEYGUARD_NATIVE_SNAPSHOTS_VERIFY=1`; [NativeStatementSnapshots.verify]).
 */
internal val SNAPSHOTS_VERIFY: Boolean = System.getenv("KEYGUARD_NATIVE_SNAPSHOTS_VERIFY") == "1"

/** TEST ONLY: the statement snapshots of one simulated device's vault, verified where [SNAPSHOTS_VERIFY]. */
internal fun testSnapshots(timeSource: TimeSource = TimeSource.Monotonic) =
    NativeStatementSnapshots(timeSource = timeSource, verify = SNAPSHOTS_VERIFY)

/** TEST ONLY: the factory of new accounts, wrapping with no hardware key. */
internal fun testNativeFactory() = NativeAccountFactory(
    crypto = testNativeCrypto,
    wrapping = NativeKeyWrapping(NoNativeHardwareKey()),
)

/**
 * TEST ONLY: a new private account on a real database, made by the factory and installed as
 * [AddNativeAccount][com.artemchep.keyguard.common.usecase.AddNativeAccount] does, but with a
 * token whose wrappings are not made, so that no Argon2id runs: tests of the store and the
 * rows do not open them. The draft's secrets stay open for the test to sign with. [schema]
 * false installs a second account on a [driver] that has one already.
 */
internal fun newTestNativeAccount(
    name: String = "Me",
    password: String? = null,
    driver: SqlDriver = openDriver(),
    schema: Boolean = true,
    type: AccountType = AccountType.Private,
): NativeTestAccount {
    if (schema) Database.Schema.create(driver)
    val database = createUploadTestDatabase(driver)
    val factory = testNativeFactory()
    val draft = factory.draft(name, type)
    val unwrapped = NativeAccountToken.WrappedSecret(salt = "", memoryKib = 0, passes = 0, lanes = 0, wrapped = "")
    val wrapped = password?.let { factory.token(draft, it) }
    val token = NativeAccountToken(
        id = "native-${draft.account.account.toString().take(8)}",
        account = draft.account.account.toString(),
        type = when (type) {
            AccountType.Private -> NativeAccountToken.Type.Private
            AccountType.Shareable -> NativeAccountToken.Type.Shareable
        },
        person = draft.account.account.toString(),
        device = draft.account.device.toString(),
        format = IMPLEMENTED_VERSION,
        sealingSecret = Base64.encode(draft.secrets.sealingSecret),
        signingSeed = wrapped?.signingSeed ?: unwrapped,
        kitCode = wrapped?.kitCode ?: unwrapped,
        deviceKeys = NativeAccountToken.DeviceKeys.InVault(
            signingSeed = Base64.encode(draft.secrets.deviceSigningSeed),
            sessionSecret = Base64.encode(draft.secrets.deviceSessionSecret),
        ),
    )
    database.transaction {
        factory.install(database, token, draft, TEST_NOW)
    }
    return NativeTestAccount(driver, database, token, draft, factory)
}

/**
 * TEST ONLY: one native account on a real database, and what a device does with it: entries
 * written straight through the protocol module's writer and the store, each taken by the
 * rules and judged by a pass, as the save of the next step will; and statements of the person.
 */
@Suppress("TooManyFunctions") // Every way a test changes the account, each checked against a rebuild.
internal class NativeTestAccount(
    val driver: SqlDriver,
    val database: Database,
    val token: NativeAccountToken,
    val draft: NativeAccountDraft,
    factory: NativeAccountFactory,
) {
    val primitives = factory.primitives
    val accountId: String = token.id
    val account: Id = draft.account.account

    /** The collection a private account was made with; a shareable account has none. */
    val collection: Id get() = draft.collection

    fun store() = NativeAccountStore(database, token, primitives)

    fun rows(store: NativeAccountStore = store()) = NativeAccountRows(database, store, primitives)

    /** The rows of this account in [table], which has an `accountId`. */
    fun count(table: String): Long = driver.executeQuery(
        identifier = null,
        sql = "SELECT COUNT(*) FROM $table WHERE accountId = ?",
        mapper = { cursor ->
            cursor.next()
            QueryResult.Value(checkNotNull(cursor.getLong(0)))
        },
        parameters = 1,
    ) { bindString(0, accountId) }.value

    /** Rebuilds the rows in one transaction. */
    fun rebuild(now: Instant = TEST_NOW) = database.transactionWithResult {
        rows().rebuild(now)
    }

    /**
     * Writes a change of [item] at [place] that sets [set] and deletes [deleted], with its
     * writer's clock [time]. The entries are taken by the rules and stored, with their
     * payloads unless [withPayload] is false, which leaves the device without them: a value
     * not received. Its first path also names [alsoNames] in `replaces`. The payload lists the
     * [blobs] of each path, as the payload of another device may. A pass judges them.
     */
    @Suppress("LongParameterList") // A change, and the ways a test bends it.
    fun write(
        place: WritePlace,
        item: Id,
        time: ULong,
        set: List<PayloadValue>,
        deleted: List<String> = emptyList(),
        withPayload: Boolean = true,
        alsoNames: List<Id> = emptyList(),
        blobs: Map<String, List<BlobRef>> = emptyMap(),
    ): List<EntryHeader> = database.transactionWithResult {
        val store = store()
        val request = ChangeRequest(place, item, time, set.map { FieldPath(it.path) }, deleted.map(::FieldPath))
        val planned = assertIs<WritePlan.Planned>(planChange(store, request, store::lastWritten)).change
        val change = planned.copy(
            paths = planned.paths.mapIndexed { index, path ->
                if (index == 0) path.copy(names = path.names + alsoNames) else path
            },
        )
        val key = checkNotNull(store.writeKey(change))
        val values = set.map { WriteValue(FieldPath(it.path), it.value, blobs[it.path].orEmpty()) }
        val device = nativeSigningKey(draft.secrets.deviceSigningSeed)
        val finished = try {
            assertIs<Finished.Written>(EntryWriter(primitives).finish(change, values, key, device))
        } finally {
            when (key) {
                is WriteKey.OfCollection -> key.secret.fill(0)
                is WriteKey.OfPrivatePart -> key.sealingSecret.fill(0)
            }
        }
        val headers = finished.entries.map { entry ->
            val holdings = store.holdings()
            val payload = entry.payload?.takeIf { withPayload }
            val answers = DeviceAnswers.of(holdings)
            assertTrue(answers.state.isActive(holdings.device))
            assertTrue(entry.typed.id !in holdings.headers)
            val answer = judgeEntry(
                entry.typed,
                holdings,
                answers.state,
                answers.keys,
                answers.headers.cutOffs,
                holdings.headers::get,
            ) { answers.headers.verdicts[it] == EntryVerdict.Counts }
            assertEquals(EntryAnswer.Take, answer)
            checkNotNull(store.storeEntry(entry.header, payload, TEST_NOW))
        }
        store.recordWritten(change.chain, finished.last)
        val ids = headers.map { it.id }.toSet()
        val payloads = headers.filter { withPayload && it.change.set.isNotEmpty() }.map { it.id }.toSet()
        store.writeFacts(pass(store, PassChange(headers = ids, payloads = payloads)).headers)
        headers
    }

    // ---------------------------------------------------------------- the save and the pass
    //
    // Every save, every pass and every statement a test makes goes through these, and each
    // ends with [checkAgainstRebuild]: a rebuild of the same facts must give the same facts
    // and the same rows.

    /** The clock of the next save: each save moves it on by a second. */
    var now: Instant = TEST_NOW

    val saver = NativeSaver(primitives)

    private fun tick(): Instant = now.also { now += 1.seconds }

    /** Saves [save] at the fixture's clock, then checks the facts and rows against a rebuild. */
    fun save(save: NativeSave): NativeSaveAnswer {
        val at = tick()
        val answer = saver.save(database, accountId, save, at)
        checkAgainstRebuild(at)
        return answer
    }

    fun save(
        vararg changes: NativeChange,
        reads: List<NativeRead> = emptyList(),
    ): NativeSaveAnswer = save(NativeSave(changes.toList(), reads))

    /** [save], which must be saved. */
    fun saved(
        vararg changes: NativeChange,
        reads: List<NativeRead> = emptyList(),
    ): NativeSaveAnswer.Saved = assertIs<NativeSaveAnswer.Saved>(save(NativeSave(changes.toList(), reads)))

    fun workedOut(workedOut: NativeWorkedOut): NativeSaveAnswer {
        val answer = saver.saveWorkedOut(database, accountId, workedOut)
        checkAgainstRebuild(now)
        return answer
    }

    /** Runs the pass by the clock at [at], then checks against a rebuild. */
    fun clock(at: Instant): Set<Id> {
        val erased = database.transactionWithResult {
            NativeClockPass(primitives).run(database, store(), at)
        }
        checkAgainstRebuild(at)
        return erased
    }

    /**
     * Stores the [entries], header and payload bytes, as an arrival would, and runs the pass
     * on them; then checks against a rebuild.
     */
    fun arrive(entries: List<Pair<ByteArray, ByteArray?>>) {
        val at = tick()
        database.transaction {
            val store = store()
            val stored = entries.map { (header, payload) ->
                checkNotNull(store.storeEntry(header, payload, at)).id to (payload != null)
            }
            NativeAccountPass(database, store, primitives).run(
                NativeStored(
                    headers = stored.mapTo(mutableSetOf()) { it.first },
                    payloads = stored.filter { it.second }.mapTo(mutableSetOf()) { it.first },
                ),
                at,
            )
        }
        checkAgainstRebuild(at)
    }

    /**
     * Deletes the rows [reads] for good with the person's seed, as under the lock, and those of
     * [withoutRevision] by their ids alone; then checks.
     */
    fun purgeRows(
        reads: List<NativeRead>,
        withoutRevision: List<String> = emptyList(),
    ): NativeHostAnswer {
        val at = tick()
        val seed = draft.secrets.personSigningSeed.copyOf()
        val answer = try {
            NativeHostSigner(testNativeCrypto).purge(database, accountId, reads, seed, at, withoutRevision)
        } finally {
            seed.fill(0)
        }
        checkAgainstRebuild(at)
        return answer
    }

    /** The header and payload bytes of the entry [id], as the store holds them. */
    fun entryBytes(id: Id): Pair<ByteArray, ByteArray?> {
        val header = database.nativeEntryQueries.getByEntryId(accountId, id.toByteArray()).executeAsOne().bytes
        val payload = database.nativePayloadQueries
            .getByEntryId(accountId, id.toByteArray())
            .executeAsOneOrNull()
            ?.bytes
        return header to payload
    }

    /** The verdict recorded on the entry [id]. */
    fun verdict(id: Id): String? = database.nativeEntryQueries
        .getByEntryId(accountId, id.toByteArray())
        .executeAsOne()
        .verdict

    /** The row of [cipherId], if this account has one. */
    fun cipher(cipherId: String) = database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()
        ?.takeIf { it.accountId == accountId }

    fun read(cipherId: String) = NativeRead(
        NativeRowKind.Cipher,
        cipherId,
        checkNotNull(cipher(cipherId)).dataRevCounter,
    )

    fun readFolder(folderId: String) = NativeRead(
        NativeRowKind.Folder,
        folderId,
        database.folderQueries.getByFolderId(folderId).executeAsOne().revision,
    )

    /**
     * After a save or a pass: a rebuild of the same facts gives the same facts and the same
     * rows, revisions aside, and a second rebuild gives what the first gave. The rebuilds are
     * rolled back, so the test goes on from the pass.
     */
    fun checkAgainstRebuild(at: Instant) {
        val before = snapshot()
        database.transaction {
            rows().rebuild(at)
            assertEquals(before, snapshot(), "A rebuild of the same facts gives other facts or rows.")
            rows().rebuild(at)
            assertEquals(before, snapshot(), "A second rebuild gives other facts or rows than the first.")
            rollback()
        }
    }

    /** The facts and rows of this account, revisions and the `meta` row aside. */
    fun snapshot(): Map<String, List<String>> = nativeSnapshot(driver, accountId)

    /** The rows [sql] gives with this account's id bound, each its [columns] joined. */
    fun rows(
        sql: String,
        columns: Int,
    ): List<String> = queryRows(driver, accountId, sql, columns)

    /** The tables a backup holds, which [backUp] copies and [restore] puts back. */
    private val backedUp = listOf(
        "nativeAccountState", "nativeStatement", "nativeEntry", "nativeEntryNames", "nativeChainTip",
        "nativePayload", "nativeKey", "nativeName", "nativeVaultIcon", "nativeBox", "nativeBlob",
        "nativeView", "nativeBlobItem",
        "nativeCopy", "nativeCopyStatement", "nativeCopyBytes", "nativeCopyEntry", "nativeCopyBlob", "nativeCopyRow",
        "cipher", "nativeItemConflict", "folder", "collection", "profile", "meta",
    )

    /** Copies the tables as a backup would. */
    fun backUp() {
        backedUp.forEach { table ->
            driver.execute(null, "DROP TABLE IF EXISTS backup_$table", 0)
            driver.execute(null, "CREATE TABLE backup_$table AS SELECT * FROM $table", 0)
        }
    }

    /** Puts the tables back as [backUp] copied them: the device restored from a backup. */
    fun restore() {
        database.transaction {
            backedUp.forEach { table ->
                driver.execute(null, "DELETE FROM $table", 0)
                driver.execute(null, "INSERT INTO $table SELECT * FROM backup_$table", 0)
            }
        }
    }

    /** The person's signer, made of the seed the draft drew. */
    fun signer(): PersonSigner {
        val sealing = SealingKeys.of(primitives, draft.secrets.sealingSecret)
        sealing.wipe()
        val seed = draft.secrets.personSigningSeed
        return PersonSigner(
            key = nativePersonSigningKey(primitives, seed),
            signKey = PublicBytes(testNativeCrypto.ed25519PublicKey(seed)),
            sealKey = sealing.publicKey,
            pqSignKey = pqSignKeyOf(primitives, seed),
        )
    }

    /** The bytes of the account's `genesis`, which the writer checks the signer's key against. */
    fun genesisOf(store: NativeAccountStore): ByteArray = checkNotNull(store.statementBytes(store.account.host))

    /**
     * Makes another collection as the host does, takes its `create`, stores its key, and rebuilds
     * the rows; by [by], a new store by default.
     */
    fun createCollection(by: NativeAccountStore? = null): Id = database.transactionWithResult {
        val store = by ?: store()
        val signed = StatementWriter(primitives).create(store.statements(), signer(), genesisOf(store))
        val created = assertIs<Signed.Done<CreatedCollection>>(signed).value
        assertEquals(StatementAnswer.Take, store.takeStatement(created.statement.bytes, TEST_NOW))
        val id = created.statement.statement.id
        store.storeKey(collection = id, keyId = created.key.id, secret = created.key.secret)
        rows(store).rebuild(TEST_NOW)
        id
    }

    /** Signs a `purge` of [items] of [of], the account's collection by default, takes it, and rebuilds the rows. */
    fun purge(
        items: List<Id>,
        of: Id = collection,
    ): FinishedStatement = database.transactionWithResult {
        val store = store()
        val signed = StatementWriter(primitives).purge(store.statements(), of, items, signer(), genesisOf(store))
        val statement = assertIs<Signed.Done<FinishedStatement>>(signed).value
        assertEquals(StatementAnswer.Take, store.takeStatement(statement.bytes, TEST_NOW))
        rows(store).rebuild(TEST_NOW)
        statement
    }
}

/**
 * TEST ONLY: the facts and rows of the account [accountId], revisions and the `meta` row aside:
 * what a pass and a rebuild of the same facts must agree on.
 */
internal fun nativeSnapshot(
    driver: SqlDriver,
    accountId: String,
): Map<String, List<String>> {
    val rows = { sql: String, columns: Int -> queryRows(driver, accountId, sql, columns) }
    return mapOf(
        "entries" to rows(
            "SELECT hex(entryId), hex(collection), readable, whole, verdict FROM nativeEntry " +
                "WHERE accountId = ? ORDER BY entryId",
            5,
        ),
        "payloads" to rows(
            "SELECT hex(entryId), state, dueSince, dueRows, lastFoundDue, erasedAt, length(bytes) " +
                "FROM nativePayload WHERE accountId = ? ORDER BY entryId",
            7,
        ),
        "views" to rows(
            "SELECT hex(viewId), hex(collection), hex(item), folderId FROM nativeView " +
                "WHERE accountId = ? ORDER BY viewId",
            4,
        ),
        "state" to rows("SELECT stateNumber, rowsModel FROM nativeAccountState WHERE accountId = ?", 2),
        "conflicts" to rows(
            "SELECT cipherId, collectionId, fieldCount FROM nativeItemConflict WHERE accountId = ? ORDER BY cipherId",
            3,
        ),
        "cipher" to rows(
            "SELECT cipherId, folderId, data, updatedAt FROM cipher WHERE accountId = ? ORDER BY cipherId",
            4,
        ),
        "folder" to rows("SELECT folderId, data FROM folder WHERE accountId = ? ORDER BY folderId", 2),
        "collection" to rows(
            "SELECT collectionId, data FROM collection WHERE accountId = ? ORDER BY collectionId",
            2,
        ),
        "profile" to rows("SELECT profileId, data FROM profile WHERE accountId = ? ORDER BY profileId", 2),
        "organization" to rows(
            "SELECT organizationId, data FROM organization WHERE accountId = ? ORDER BY organizationId",
            2,
        ),
    ) + keptCopiesSnapshot(driver, accountId)
}

/** TEST ONLY: the kept copies of the account: a rebuild never fixes one again and never loses one. */
private fun keptCopiesSnapshot(
    driver: SqlDriver,
    accountId: String,
): Map<String, List<String>> {
    val rows = { sql: String, columns: Int -> queryRows(driver, accountId, sql, columns) }
    return mapOf(
        "copies" to rows(
            "SELECT hex(collection), hex(loss), hex(device) FROM nativeCopy WHERE accountId = ? " +
                "ORDER BY 1, 2",
            3,
        ),
        "copyStatements" to rows(
            "SELECT hex(loss), hex(statementId), beside, personSigned, deviceSigned FROM nativeCopyStatement " +
                "WHERE accountId = ? ORDER BY 1, 2",
            5,
        ),
        "copyBytes" to rows(
            "SELECT hex(statementId), hex(bytes) FROM nativeCopyBytes WHERE accountId = ? ORDER BY 1",
            2,
        ),
        "copyEntries" to rows(
            "SELECT hex(collection), hex(loss), hex(entryId), signed, payload FROM nativeCopyEntry " +
                "WHERE accountId = ? ORDER BY 1, 2, 3",
            5,
        ),
        "copyBlobs" to rows(
            "SELECT hex(collection), hex(loss), hex(blobId) FROM nativeCopyBlob WHERE accountId = ? ORDER BY 1, 2, 3",
            3,
        ),
        "copyRows" to rows(
            "SELECT rowId, hex(collection), hex(item) FROM nativeCopyRow WHERE accountId = ? ORDER BY 1",
            3,
        ),
    )
}

/** TEST ONLY: the rows [sql] gives with [accountId] bound, each its [columns] joined. */
internal fun queryRows(
    driver: SqlDriver,
    accountId: String,
    sql: String,
    columns: Int,
): List<String> = driver.executeQuery(
    identifier = null,
    sql = sql,
    mapper = { cursor ->
        val rows = mutableListOf<String>()
        while (cursor.next().value) {
            rows += (0 until columns).joinToString(separator = "|") { cursor.getString(it) ?: "NULL" }
        }
        QueryResult.Value(rows)
    },
    parameters = 1,
) { bindString(0, accountId) }.value

/** TEST ONLY: a value of a part. */
internal fun value(
    path: String,
    json: String,
) = PayloadValue(path, json)

/** TEST ONLY: a new item's id. */
internal fun newItemId(): Id = Id.of(testNativeCrypto.randomBytes(16))

/** TEST ONLY: the value read, or a failure. */
internal fun <T> Read<T>.ok(): T = assertIs<Read.Ok<T>>(this).value

/**
 * TEST ONLY: the blob store of native accounts over [db], its directories under [root], a new
 * temporary directory unless given, as the platforms place them beside the pending uploads.
 * [onDirectory] runs each time the store asks for one of its directories, by its namespace.
 * The store reads the time from [clock].
 */
internal fun testNativeBlobStore(
    db: VaultDatabaseManager,
    root: java.nio.file.Path = kotlin.io.path.createTempDirectory("native-blobs"),
    onDirectory: suspend (namespace: String) -> Unit = {},
    clock: kotlin.time.Clock = kotlin.time.Clock.System,
) = NativeBlobStore(
    db = db,
    dirProvider = object : PendingUploadDirProvider {
        override suspend fun get(scope: PendingUploadScope): PendingUploadDirectory {
            onDirectory(scope.namespace)
            return PendingUploadDirectory(
                root = root.toLocalPath(),
                relativePath = AtomicRelativePath.fromComponents(
                    AtomicPathComponent.parse(scope.namespace),
                    AtomicPathComponent.parse(scope.accountId),
                ),
            )
        }
    },
    crypto = testNativeCrypto,
    clock = clock,
)
