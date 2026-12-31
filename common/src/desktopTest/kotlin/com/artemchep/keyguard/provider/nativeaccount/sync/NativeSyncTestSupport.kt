@file:Suppress("TooManyFunctions") // The devices, their pairing, their streams and what the tests compare.

package com.artemchep.keyguard.provider.nativeaccount.sync

import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionRead
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.give.PeerHas
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceJoiner
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceMember
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingStep
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.NativeTestAccount
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeAttachmentDownloadSettings
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativePersonSigningKey
import com.artemchep.keyguard.provider.nativeaccount.hasSupportedFormat
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.nativeSnapshot
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.queryRows
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.testSnapshots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/** TEST ONLY: the app's side of pairing, wrapping with no hardware key. */
internal val testEnrolment = NativeDeviceEnrolment(
    testNativeCrypto,
    NativeKeyWrapping(NoNativeHardwareKey()),
)

/** TEST ONLY: how a session's Bundle message carries each `deviceAdd` once: the format's. */
internal val testNaming: BundleNaming = BundleNaming.of(testEnrolment.primitives)

/** TEST ONLY: a wrapping that is not made, so that no Argon2id runs: the tests open none. */
private val UNWRAPPED = NativeAccountToken.WrappedSecret(salt = "", memoryKib = 0, passes = 0, lanes = 0, wrapped = "")

/**
 * TEST ONLY: one device of a native account, on a real database of its own, with the vault's
 * lock, its sessions and its saves. [restart] throws its process state away: new objects on the
 * same database. After every arrival it is compared with a rebuild of what it holds.
 */
internal class SyncDevice(
    val name: String,
    val driver: SqlDriver,
    val database: Database,
    val token: NativeAccountToken,
    private val personSeed: ByteArray,
    private val sealingSecret: ByteArray,
    /** Where the device keeps its blob files: its own temporary directory. */
    val blobRoot: java.nio.file.Path = kotlin.io.path.createTempDirectory("native-device-blobs"),
    /** The first device's account as the fixture made it, which writes changes by hand; null for one paired in. */
    val testAccount: NativeTestAccount? = null,
    /** Different accounts in one test vault can share the same serialized writer. */
    val manager: SerializedTestDatabaseManager = SerializedTestDatabaseManager(database),
) {
    /** How long this device's sessions held the lock: each hold, the longest and their sum. */
    val lockHolds = LockHolds()

    /** How many of this device's sessions wait for the lock now: a test that holds it sees who queues behind it. */
    val lockWaiters = java.util.concurrent.atomic.AtomicInteger()

    /** The jobs of the coroutines of this device's sessions that wait for the lock now. */
    val lockWaiting: MutableSet<kotlinx.coroutines.Job> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Called inside the lock, before each hold of a session, with the job of the coroutine that
     * asked for it: a test may hold the lock there.
     */
    var insideLock: suspend (caller: kotlinx.coroutines.Job?) -> Unit = {}

    /**
     * The lock of [manager], each hold of a session timed into [lockHolds], each session that
     * waits for it counted in [lockWaiters] and its coroutine's job kept in [lockWaiting].
     */
    private val timedManager = object : VaultDatabaseManager by manager {
        override fun <T> mutate(
            tag: String,
            block: suspend (Database) -> T,
        ): com.artemchep.keyguard.common.io.IO<T> = {
            val caller = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            lockWaiters.incrementAndGet()
            caller?.let(lockWaiting::add)
            var acquired = false
            try {
                manager.mutate(tag) { database ->
                    acquired = true
                    lockWaiters.decrementAndGet()
                    caller?.let(lockWaiting::remove)
                    val mark = TimeSource.Monotonic.markNow()
                    try {
                        insideLock(caller)
                        block(database)
                    } finally {
                        lockHolds.add(mark.elapsedNow())
                    }
                }()
            } finally {
                if (!acquired) {
                    lockWaiters.decrementAndGet()
                    caller?.let(lockWaiting::remove)
                }
            }
        }
    }

    /**
     * What this device's sessions gave their writers that was made from a state that is not the
     * account's any more ([NativeSyncObserver.given]): each, as "kind made from, current".
     */
    val givenStale = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** Every message this device's sessions gave their writers, by peer, as [NativeSyncObserver.given] told it. */
    val givenMessages = java.util.concurrent.ConcurrentLinkedQueue<Pair<Id, SessionMessage>>()

    /** Called under the lock after the frames of a message have been queued. */
    var onGiven: (SessionMessage) -> Unit = {}

    /** Whether each arrival is compared with a rebuild; off for an account too large for it. */
    var checkArrivals = true
    val accountId: String = token.id
    val device: Id = Id.parseHex(checkNotNull(token.device))

    /** The device's primitives; a test may wrap them, to count what is opened. */
    var primitives: Primitives = testEnrolment.primitives

    // A worker ticking the clock must not overwrite a time jump made by the test.
    private val time = AtomicReference(TEST_NOW)
    var now: Instant
        get() = time.get()
        set(value) = time.set(value)

    val clock = object : Clock {
        override fun now(): Instant = time.getAndUpdate { it + 1.milliseconds }
    }

    /** Called before the session takes the lock to make and queue its next slice. */
    var beforeSend: suspend (peer: Id) -> Unit = {}

    /** Called when the turn of a slice of a hand-over of this device came, before the driver takes it. */
    var beforeSliceTurn: suspend (peer: Id) -> Unit = {}

    var beforeRotation: suspend () -> Unit = {}

    /** Called when a session of this device handles a change of the state, before it makes its view. */
    var beforeStateChanged: suspend (peer: Id) -> Unit = {}

    /** Called after the lock is released for the first slice of a new plan. */
    var onPlanned: suspend (peer: Id, plan: NativeHandOverPlan) -> Unit = { _, _ -> }

    /** Called with each bundle a session of this device read, before it is judged. */
    var onBundleRead: suspend (peer: Id, bundle: NativeReadBundle) -> Unit = { _, _ -> }

    /** Called after each piece of a blob a session of this device fetched was written. */
    var onBlobPiece: suspend (peer: Id, blob: Id, received: Long, size: Long) -> Unit = { _, _, _, _ -> }

    /** Whether this device's sessions hand and fetch blobs; read when its sessions are made. */
    var blobsOn = true

    /** How long a fetch of this device's sessions waits without a byte; read when its sessions are made. */
    var fetchStallMillis = NATIVE_FETCH_STALL_MILLIS

    /** Monotonic time for both session deadlines and file transfers, read when the sessions are made. */
    var fetchTimeSource: TimeSource = TimeSource.Monotonic

    /** Off for short real-time tests. The network simulator also drives the session's idle timer. */
    var tickMillis = 0L

    /** The planned rows of a slice of this device's hand-overs; read when its sessions are made. */
    var sliceRows: Int? = null

    /** The grace of an ask of this device's sessions; read when its sessions are made. */
    var askGraceMillis = com.artemchep.keyguard.feature.nativeaccount.session.ASK_GRACE_MILLIS

    /** The ids a session of this device records of its peer at most; read when its sessions are made. */
    var idsLimit = NATIVE_SESSION_IDS_LIMIT

    /** The asks of a peer a session of this device keeps at most; read when its sessions are made. */
    var asksLimit = com.artemchep.keyguard.feature.nativeaccount.session.ASKS_LIMIT

    /** The asks of a peer a session of this device could not answer that it keeps at most; read when made. */
    var keptLimit = NATIVE_KEPT_ASKS

    /** Where the first page of asks of this device's sessions starts; read when its sessions are made. */
    var random: kotlin.random.Random = kotlin.random.Random.Default

    /** What each person may make this device take in a day; read when its sessions are made. */
    var intakeLimits = com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits()

    /** The transport versions this device's sessions list, to play another build; read when its sessions are made. */
    var transports: List<ULong> = com.artemchep.keyguard.feature.nativeaccount.codec.TRANSPORT_VERSIONS

    /** The format versions this device's sessions read, to play another build; read when its sessions are made. */
    var formats: List<ULong> = listOf(com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION)

    /** The arrivals this device committed. */
    val arrivals = AtomicLong()
    var onArrival: () -> Unit = {}

    private val observer = object : NativeSyncObserver {
        override suspend fun arrived(accountId: String) {
            arrivals.incrementAndGet()
            onArrival()
            if (checkArrivals) check()
        }

        override suspend fun beforeSend(
            accountId: String,
            peer: Id,
        ) = this@SyncDevice.beforeSend(peer)

        override suspend fun planned(
            accountId: String,
            peer: Id,
            plan: NativeHandOverPlan,
        ) = onPlanned(peer, plan)

        override suspend fun beforeRotation(
            accountId: String,
            peer: Id,
        ) = this@SyncDevice.beforeRotation()

        override suspend fun beforeStateChanged(
            accountId: String,
            peer: Id,
        ) = this@SyncDevice.beforeStateChanged(peer)

        override suspend fun beforeSliceTurn(
            accountId: String,
            peer: Id,
        ) = this@SyncDevice.beforeSliceTurn(peer)

        override suspend fun bundleRead(
            accountId: String,
            peer: Id,
            bundle: NativeReadBundle,
        ) = onBundleRead(peer, bundle)

        override suspend fun blobPiece(
            accountId: String,
            peer: Id,
            blob: Id,
            received: Long,
            size: Long,
        ) = onBlobPiece(peer, blob, received, size)

        override fun given(
            accountId: String,
            peer: Id,
            message: SessionMessage,
            madeFrom: Long,
            current: Long,
        ) {
            givenMessages += peer to message
            onGiven(message)
            if (madeFrom != current) givenStale += "${message::class.simpleName} made from $madeFrom, given at $current"
        }
    }

    /** The device's blob store, over [blobRoot]. */
    var blobs: NativeBlobStore = testNativeBlobStore(manager, blobRoot, clock = clock)
        private set

    /** The statement snapshots of the device's vault: a new, empty one with each [restart]. */
    var snapshots: NativeStatementSnapshots = testSnapshots()
        private set

    var sessions: NativeSessions = newSessions()
        private set

    private fun newSessions() = NativeSessions(
        timedManager,
        testNativeCrypto,
        clock,
        tickMillis = tickMillis,
        observer = observer,
        blobs = blobs.takeIf { blobsOn },
        fetchStallMillis = fetchStallMillis,
        sliceRows = sliceRows,
        askGraceMillis = askGraceMillis,
        idsLimit = idsLimit,
        asksLimit = asksLimit,
        keptLimit = keptLimit,
        random = random,
        intakeLimits = intakeLimits,
        transports = transports,
        formats = formats,
        timeSource = fetchTimeSource,
        snapshots = snapshots,
    )

    /**
     * Throws the process state away: the sessions, the blob store, the statement snapshots, and
     * every object over the database.
     */
    fun restart() {
        blobs = testNativeBlobStore(manager, blobRoot, clock = clock)
        snapshots.close()
        snapshots = testSnapshots()
        sessions = newSessions()
    }

    /** Read a paired vault from disk again. Only the fixture's unlocked keys and wall time carry over. */
    fun reopened(
        driver: SqlDriver,
        blobRoot: java.nio.file.Path = this.blobRoot,
    ): SyncDevice {
        val database = createUploadTestDatabase(driver)
        val token = database.accountQueries.get().executeAsList()
            .mapNotNull { it.data_ as? NativeAccountToken }
            .single { it.id == accountId }
        return SyncDevice(
            name = name,
            driver = driver,
            database = database,
            token = token,
            personSeed = personSeed.copyOf(),
            sealingSecret = Base64.decode(token.sealingSecret),
            blobRoot = blobRoot,
        ).also { it.now = now }
    }

    fun save(
        vararg changes: NativeChange,
        reads: List<NativeRead> = emptyList(),
    ): NativeSaveAnswer = runBlocking {
        val save = NativeAccountSave(manager, testNativeCrypto, clock, sessions, snapshots)
        save(accountId, NativeSave(changes.toList(), reads)).bind()
    }.also { checkAgainstRebuild() }

    fun saved(
        vararg changes: NativeChange,
        reads: List<NativeRead> = emptyList(),
    ): NativeSaveAnswer.Saved = assertIs<NativeSaveAnswer.Saved>(save(*changes, reads = reads))

    fun host() = NativeHostStatements(
        db = manager,
        crypto = testNativeCrypto,
        wrapping = NativeKeyWrapping(NoNativeHardwareKey()),
        clock = clock,
        blobs = blobs,
        sessions = sessions,
    )

    /**
     * Removes [device] of the person, with their seed, as the use case does after the app
     * password; then, unless not [checked], checks the rows against a rebuild.
     */
    suspend fun removeDevice(
        device: Id,
        lost: Boolean = false,
        checked: Boolean = true,
    ): NativeHostAnswer {
        val seed = personSeed.copyOf()
        return try {
            host().removeDeviceWithSeed(accountId, device, lost, seed)
        } finally {
            seed.fill(0)
        }.also { if (checked) check() }
    }

    /** Deletes the rows [reads] for good, as the host's `purge` does after the app password. */
    fun purge(reads: List<NativeRead>): NativeHostAnswer = runBlocking {
        val seed = personSeed.copyOf()
        try {
            com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner(testNativeCrypto, snapshots)
                .let { signer ->
                    manager.mutate("purge") { signer.purge(it, accountId, reads, seed, clock.now()) }.bind()
                }
        } finally {
            seed.fill(0)
        }.also {
            sessions.changed(accountId)
            checkAgainstRebuild()
        }
    }

    /**
     * Signs as the host's commands do after the app password: [block] with the host's signer,
     * the person's seed (a copy, wiped after) and the time, under the lock; the sessions are told
     * of what was signed, and the rows are checked against a rebuild.
     */
    fun signed(block: (NativeHostSigner, Database, ByteArray, Instant) -> NativeHostAnswer): NativeHostAnswer =
        runBlocking {
            val seed = personSeed.copyOf()
            val signer = NativeHostSigner(testNativeCrypto, snapshots)
            try {
                manager.mutate("host") { block(signer, it, seed, clock.now()) }.bind()
            } finally {
                seed.fill(0)
            }.also { answer ->
                if (answer is NativeHostAnswer.Signed) sessions.changed(accountId)
                check()
            }
        }

    /** The person's signer, made of the person's seed: the caller signs with it at once. */
    fun signer(): PersonSigner {
        val sealing = SealingKeys.of(primitives, sealingSecret)
        sealing.wipe()
        return PersonSigner(
            key = nativePersonSigningKey(primitives, personSeed),
            signKey = PublicBytes(testNativeCrypto.ed25519PublicKey(personSeed)),
            sealKey = sealing.publicKey,
            pqSignKey = pqSignKeyOf(primitives, personSeed),
        )
    }

    /** A copy of the person's sealing secret, for a test that opens a keybox itself. */
    fun sealingSecretCopy(): ByteArray = sealingSecret.copyOf()

    /** The person's signer, for a pairing this device shows. */
    fun personKeys(): PairingInput.PersonKeys {
        val sealing = SealingKeys.of(primitives, sealingSecret)
        sealing.wipe()
        val signer = PersonSigner(
            key = nativePersonSigningKey(primitives, personSeed),
            signKey = PublicBytes(testNativeCrypto.ed25519PublicKey(personSeed)),
            sealKey = sealing.publicKey,
            pqSignKey = pqSignKeyOf(primitives, personSeed),
        )
        return PairingInput.PersonKeys(signer, personSeed.copyOf(), sealingSecret.copyOf())
    }

    fun <T> locked(block: (Database) -> T): T = runBlocking { manager.mutate("test") { block(it) }.bind() }

    fun store() = NativeAccountStore(database, token, primitives)

    fun cipher(cipherId: String) = database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()
        ?.takeIf { it.accountId == accountId }

    fun read(cipherId: String) = NativeRead(
        com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind.Cipher,
        cipherId,
        checkNotNull(cipher(cipherId)).dataRevCounter,
    )

    fun rows(
        sql: String,
        columns: Int,
    ): List<String> = queryRows(driver, accountId, sql, columns)

    fun stateNumber(): Long = locked { store().stateNumber() }

    fun inboxCount(): Long = locked { it.nativeInboxQueries.countByAccountId(accountId).executeAsOne() }

    /**
     * What two devices of the account must agree on once they synced: the statements, headers
     * and payloads they hold, and the rows they show, the account's local id, the revisions and
     * the person's profile aside.
     */
    fun synced(): Map<String, List<String>> {
        val own = { text: String -> text.replace(accountId, "ACCOUNT") }
        return mapOf(
            "statements" to rows(
                "SELECT hex(statementId), state, length(bytes) FROM nativeStatement WHERE accountId = ? ORDER BY 1",
                3,
            ),
            "entries" to rows("SELECT hex(entryId), verdict FROM nativeEntry WHERE accountId = ? ORDER BY 1", 2),
            "payloads" to rows(
                "SELECT hex(entryId), state, length(bytes) FROM nativePayload WHERE accountId = ? ORDER BY 1",
                3,
            ),
            "cipher" to rows("SELECT cipherId, folderId, data FROM cipher WHERE accountId = ? ORDER BY 1", 3).map(own),
            "folder" to rows("SELECT folderId, data FROM folder WHERE accountId = ? ORDER BY 1", 2).map(own),
            "collection" to rows(
                "SELECT collectionId, data FROM collection WHERE accountId = ? ORDER BY 1",
                2,
            ).map(own),
        )
    }

    /** The facts, rows and asks of this device: what a rebuild must give again. */
    private fun snapshot(): Map<String, List<String>> = nativeSnapshot(driver, accountId) + mapOf(
        "asks" to rows(
            "SELECT hex(collection), hex(item), kind, hex(entryId) FROM nativeAsk WHERE accountId = ? " +
                "ORDER BY 1, 2, 3, 4",
            4,
        ),
        // What is still to be left is no fact a rebuild works out: it leaves it as it is.
        "outbox" to rows(
            "SELECT hex(receiver), kind, hex(objectId), addedAt FROM nativeOutbox WHERE accountId = ? " +
                "ORDER BY 1, 2, 3",
            4,
        ),
    )

    /** The rows of what is still to be left for [receiver]: kind and id, oldest first. */
    fun outbox(receiver: Id): List<String> {
        val hex = receiver.toByteArray().toHexString()
        return rows(
            "SELECT kind, hex(objectId) FROM nativeOutbox WHERE accountId = ? AND receiver = x'$hex' " +
                "ORDER BY addedAt, 1, 2",
            2,
        )
    }

    /** A rebuild of the same facts gives the same facts, rows and asks; it is rolled back. */
    fun checkAgainstRebuild() = runBlocking { check() }

    private suspend fun check() {
        manager.mutate("check") { database ->
            val before = snapshot()
            database.transaction {
                NativeAccountRows(database, store(), primitives).rebuild(now)
                assertEquals(before, snapshot(), "$name: a rebuild of the same facts gives other facts or rows.")
                rollback()
            }
        }.bind()
    }

    override fun toString(): String = name
}

/** TEST ONLY: the holds of a lock, timed. */
internal class LockHolds {
    private val holds = java.util.concurrent.ConcurrentLinkedQueue<Duration>()

    fun add(hold: Duration) {
        holds += hold
    }

    fun clear() = holds.clear()

    val count: Int get() = holds.size

    val longest: Duration get() = holds.maxOrNull() ?: Duration.ZERO

    val sum: Duration get() = holds.fold(Duration.ZERO, Duration::plus)
}

/** TEST ONLY: the first device of a new private account, made by the factory. */
internal fun firstDevice(
    name: String = "A",
    driver: SqlDriver = openDriver(),
    type: com.artemchep.keyguard.feature.nativeaccount.model.AccountType =
        com.artemchep.keyguard.feature.nativeaccount.model.AccountType.Private,
): SyncDevice {
    val account: NativeTestAccount = newTestNativeAccount(driver = driver, type = type)
    return SyncDevice(
        name = name,
        driver = account.driver,
        database = account.database,
        token = account.token,
        personSeed = account.draft.secrets.personSigningSeed.copyOf(),
        sealingSecret = account.draft.secrets.sealingSecret.copyOf(),
        testAccount = account,
    )
}

/**
 * TEST ONLY: a new device of the account of [shower], on a database of its own, added through
 * the module's pairing state machines run in memory: the code, the
 * digits both confirm, the statements, the `deviceAdd` signed by both, the person's keys sealed
 * to it. Each side's app does what [NativeDeviceEnrolment] does.
 */
internal fun pairDevice(
    shower: SyncDevice,
    name: String,
    driver: SqlDriver = openDriver(),
    /** What the new device's `deviceAdd` calls it, and its platform. */
    label: String? = null,
    platform: String? = null,
): SyncDevice {
    val (keys, joined) = pairOnShower(shower, label, platform)
    Database.Schema.create(driver)
    val database = createUploadTestDatabase(driver)
    val token = testEnrolment.token(joined, keys) { _, _ -> UNWRAPPED }
    database.transaction { testEnrolment.install(database, token, joined, shower.now) }
    val device = SyncDevice(
        name = name,
        driver = driver,
        database = database,
        token = token,
        personSeed = joined.secrets.signingSeed.copyOf(),
        sealingSecret = joined.secrets.sealingSecret.copyOf(),
    )
    joined.secrets.signingSeed.fill(0)
    joined.secrets.sealingSecret.fill(0)
    keys.close()
    check(Base64.decode(token.sealingSecret).isNotEmpty())
    check(token.hasSupportedFormat)
    device.now = shower.now
    device.checkAgainstRebuild()
    return device
}

/**
 * TEST ONLY: the id of a new device of the account of [shower], paired as [pairDevice] pairs one,
 * of which only the shower's side is kept: no database is made for the new device, and the
 * shower's rows are not checked against a rebuild. A test that pairs hundreds of devices it never
 * runs uses it.
 */
internal fun addDevice(shower: SyncDevice): Id {
    val (keys, joined) = pairOnShower(shower, label = null, platform = null, checked = false)
    joined.secrets.signingSeed.fill(0)
    joined.secrets.sealingSecret.fill(0)
    keys.close()
    return joined.deviceAdd.statement.id
}

/**
 * Flow 1 between [shower] and the keys of a new device, run in memory; the shower takes its
 * end, and, where [checked], its rows are checked against a rebuild. The new device's keys and
 * its end, for the caller to install, close and wipe.
 */
private fun pairOnShower(
    shower: SyncDevice,
    label: String?,
    platform: String?,
    checked: Boolean = true,
): Pair<NativeDeviceKeys, PairingEnd.Joined> {
    val crypto = testNativeCrypto
    val primitives = testEnrolment.primitives
    val keys = testEnrolment.newDeviceKeys(label, platform)
    val inputs = checkNotNull(shower.locked { testEnrolment.showerInputs(it, shower.accountId) })
    val code = NativePairingCode(
        crypto.randomBytes(32),
        inputs.handshakeKey,
        1_794_816_000L,
        null,
        null,
        PairingPurpose.AddDevice,
    )
    // The two sides of one Noise handshake share its hash.
    val hh = PublicBytes(crypto.randomBytes(32))
    val showerSide = AddDeviceMember(
        primitives,
        code,
        PairingHandshake(hh, inputs.handshakeKey, keys.handshakeKey),
        crypto.randomBytes(32),
        inputs.statements,
        inputs.basis,
    )
    val readerSide = AddDeviceJoiner(
        primitives,
        code,
        PairingHandshake(hh, keys.handshakeKey, inputs.handshakeKey),
        crypto.randomBytes(32),
        keys.joining,
    )
    val ends = runPairing(showerSide, readerSide) { shower.personKeys() }
    val added = assertIs<PairingEnd.Added>(ends.first)
    val joined = assertIs<PairingEnd.Joined>(ends.second)
    shower.locked { database ->
        database.transactionWithResult { testEnrolment.takeAdded(database, shower.accountId, added, shower.now) }
    }
    shower.sessions.changed(shower.accountId)
    if (checked) shower.checkAgainstRebuild()
    return keys to joined
}

/** Runs the two sides of flow 1 against each other, every message cut into frames and joined. */
private fun runPairing(
    shower: AddDeviceMember,
    reader: AddDeviceJoiner,
    personKeys: () -> PairingInput.PersonKeys,
): Pair<PairingEnd?, PairingEnd?> {
    val run = PairingRun(personKeys)
    run.handle(0, shower.start())
    run.handle(1, reader.start())
    var steps = 0
    while (run.queue.isNotEmpty() && steps++ < PAIRING_STEPS) {
        val (side, input) = run.queue.removeAt(0)
        run.handle(side, if (side == 0) shower.step(input) else reader.step(input))
        if (input is PairingInput.PersonKeys) {
            input.signingSeed.fill(0)
            input.sealingSecret.fill(0)
        }
    }
    return run.ends[0] to run.ends[1]
}

private const val PAIRING_STEPS = 200

/** What both sides of a pairing in memory share: the frames, the inputs that wait, the ends. */
private class PairingRun(private val personKeys: () -> PairingInput.PersonKeys) {
    private val writers = listOf(FrameWriter(), FrameWriter())
    private val joiners = listOf(FrameJoiner(), FrameJoiner())
    val queue = ArrayDeque<Pair<Int, PairingInput>>()
    val ends = arrayOfNulls<PairingEnd>(2)

    fun handle(
        side: Int,
        step: PairingStep,
    ) {
        step.send.forEach { message -> writers[side].frames(message).forEach { deliver(1 - side, it) } }
        when (step.ask) {
            is PairingAsk.ShowDigits -> queue += side to PairingInput.DigitsConfirmed
            PairingAsk.AppPassword -> queue += side to personKeys()
            PairingAsk.HeldNow -> error("Flow 1 never asks for the holdings")
            is PairingAsk.AcceptAccount -> error("A device that read the code never asks to accept the account")
            null -> Unit
        }
        step.end?.let { ends[side] = it }
    }

    private fun deliver(
        side: Int,
        frame: ByteArray,
    ) {
        when (val joined = joiners[side].accept(frame)) {
            is Joined.Message -> joined.messages.forEach { queue += side to PairingInput.Arrived(it) }
            Joined.More -> Unit
            is Joined.Refused -> error("The frames broke: ${joined.reason}")
        }
    }
}

// ---------------------------------------------------------------------------- streams

/**
 * TEST ONLY: a stream between two devices in memory, each message one frame. With a [budget],
 * the stream is cut after that many messages, both ways counted: a session cut in the middle.
 */
internal class MemoryLink(
    private val budget: Int? = null,
    private val counter: AtomicLong,
    /** How long each message takes to write: a slow stream. */
    private val writeDelayMillis: Long = 0,
) {
    private val ab = Channel<ByteArray>(Channel.UNLIMITED)
    private val ba = Channel<ByteArray>(Channel.UNLIMITED)
    private val sent = AtomicLong()

    /** The stream was cut by its budget. */
    @Volatile
    var wasCut = false
        private set

    val a: End = End(ba, ab)
    val b: End = End(ab, ba)

    fun cut() {
        ab.close()
        ba.close()
    }

    inner class End(
        private val incoming: Channel<ByteArray>,
        private val outgoing: Channel<ByteArray>,
    ) : ByteStream {
        /** The messages this end wrote. */
        val written = AtomicLong()

        /** The bytes of the messages this end wrote. */
        val bytes = AtomicLong()

        override suspend fun read(): ByteArray? = incoming.receiveCatching().getOrNull()

        override suspend fun write(bytes: ByteArray) {
            if (writeDelayMillis > 0) delay(writeDelayMillis)
            if (budget != null && sent.incrementAndGet() > budget) {
                wasCut = true
                cut()
                return
            }
            written.incrementAndGet()
            this.bytes.addAndGet(bytes.size.toLong())
            counter.incrementAndGet()
            outgoing.trySend(bytes)
        }

        override suspend fun awaitWritable() = Unit

        override suspend fun close() {
            cut()
        }
    }
}

/** A session that ran: its devices, its stream's two ends, and how each side ended. */
internal class RunningLink(
    val a: SyncDevice,
    val b: SyncDevice,
    val link: MemoryLink,
) {
    val jobs = mutableListOf<Job>()
    val ends = java.util.concurrent.ConcurrentHashMap<String, NativeSessionEnd>()

    /** Wait for both live sessions. A quiet stream or a closed session alone is insufficient. */
    suspend fun awaitOpenAndSettled() = withTimeout(10_000) {
        assertTrue(a.sessions.awaitSettled(a.accountId, b.device))
        assertTrue(b.sessions.awaitSettled(b.accountId, a.device))
        assertTrue(ends.isEmpty(), "A session ended: $ends")
    }
}

/** Starts a session between [a] and [b] over a new stream, with the sessions each holds now. */
internal fun CoroutineScope.link(
    a: SyncDevice,
    b: SyncDevice,
    counter: AtomicLong,
    budget: Int? = null,
    writeDelayMillis: Long = 0,
    /** What [a] sends is read, changed by this, and written again: a peer that misbehaves. */
    tamper: ((SessionMessage) -> List<SessionMessage>)? = null,
): RunningLink {
    val link = MemoryLink(budget, counter, writeDelayMillis)
    val running = RunningLink(a, b, link)
    val aEnd: ByteStream = tamper?.let { TamperingStream(link.a, it) } ?: link.a
    running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, aEnd) }
    running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, link.b) }
    return running
}

/**
 * TEST ONLY: a stream that reads each message its device writes, as the session's frames,
 * hands it to [tamper], and writes what that gives, cut into frames again and numbered anew.
 */
internal class TamperingStream(
    private val inner: ByteStream,
    private val tamper: (SessionMessage) -> List<SessionMessage>,
) : ByteStream by inner {
    private val joiner = FrameJoiner()
    private val writer = FrameWriter()

    override suspend fun write(bytes: ByteArray) {
        when (val joined = joiner.accept(bytes)) {
            Joined.More -> Unit

            is Joined.Refused -> error("The frames broke: ${joined.reason}")

            is Joined.Message -> joined.messages.forEach { message ->
                val read = SessionMessages.read(message, testNaming) as SessionRead.Ok
                tamper(read.message).forEach { changed ->
                    writer.frames(SessionMessages.write(changed, testNaming)).forEach { inner.write(it) }
                }
            }
        }
    }
}

/**
 * TEST ONLY: a stream whose [awaitWritable] suspends while it is [held], as a link that does
 * not drain; [waiting] is `true` while a writer waits in it.
 */
internal class GatedStream(private val inner: ByteStream) : ByteStream by inner {
    private val open = kotlinx.coroutines.flow.MutableStateFlow(true)

    val waiting = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun hold() {
        open.value = false
    }

    fun release() {
        open.value = true
    }

    override suspend fun awaitWritable() {
        if (!open.value) {
            waiting.value = true
            open.first { it }
            waiting.value = false
        }
        inner.awaitWritable()
    }
}

/**
 * TEST ONLY: a stream whose [write], while it is held ([hold]), waits after it was called and
 * before it gives the frame to [inner]: with [nonCancellable], at a point a cancellation does not
 * reach, so that the write completes once [release]d. [held] counts the writes that wait in it.
 */
internal class HeldWriteStream(
    private val inner: ByteStream,
    private val nonCancellable: Boolean = false,
) : ByteStream by inner {
    private val open = kotlinx.coroutines.flow.MutableStateFlow(true)

    val held = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun hold() {
        open.value = false
    }

    fun release() {
        open.value = true
    }

    override suspend fun write(bytes: ByteArray) {
        if (open.value) return inner.write(bytes)
        held.update { it + 1 }
        try {
            if (nonCancellable) {
                // Past its last point of suspension: it gives the frame whatever happens.
                withContext(NonCancellable) {
                    open.first { it }
                    inner.write(bytes)
                }
            } else {
                open.first { it }
                inner.write(bytes)
            }
        } finally {
            held.update { it - 1 }
        }
    }
}

/**
 * TEST ONLY: a stream that writes through to [inner] until a whole message [cutWhen] says yes:
 * then it is cut, that message's last frame and everything after unwritten. A stream that dies
 * after a hand-over was queued and before it was written.
 */
internal class CuttingStream(
    private val inner: ByteStream,
    private val cut: () -> Unit,
    private val cutWhen: (SessionMessage) -> Boolean,
) : ByteStream by inner {
    private val joiner = FrameJoiner()

    @Volatile
    var wasCut = false
        private set

    override suspend fun write(bytes: ByteArray) {
        if (wasCut) return
        val joined = joiner.accept(bytes)
        val hit = joined is Joined.Message && joined.messages.any { message ->
            (SessionMessages.read(message, testNaming) as? SessionRead.Ok)?.message?.let(cutWhen) == true
        }
        if (hit) {
            wasCut = true
            cut()
            return
        }
        inner.write(bytes)
    }
}

/**
 * Waits until no frame was written for a while. With [links], it waits as long as it must and
 * no longer: until every session of theirs is settled or closed, and no frame moved since the
 * last look; else, as without them, until no frame was written for [QUIET_MILLIS].
 */
internal suspend fun awaitQuiet(
    counter: AtomicLong,
    vararg links: RunningLink,
) {
    var last = -1L
    var still = 0
    var settled = 0
    while (still < QUIET_MILLIS / POLL_MILLIS && (links.isEmpty() || settled < SETTLED_POLLS)) {
        delay(POLL_MILLIS)
        val now = counter.get()
        val moved = now != last
        last = now
        still = if (moved) 0 else still + 1
        settled = if (!moved && links.all { it.isSettled() }) settled + 1 else 0
    }
}

/**
 * Each side of the session is settled, or its run has ended. A side that has not opened yet is
 * neither: taken for closed, a few quiet looks at a round's start would end the wait before it.
 */
private fun RunningLink.isSettled(): Boolean {
    fun SyncDevice.settledWith(peer: SyncDevice) = ends.containsKey(name) ||
        (sessions.isOpen(accountId, peer.device) && sessions.isSettled(accountId, peer.device))
    return a.settledWith(b) && b.settledWith(a)
}

private const val QUIET_MILLIS = 300L
private const val POLL_MILLIS = 10L
private const val SETTLED_POLLS = 3

/**
 * TEST ONLY: runs a session between every two of [devices], in the order [order] gives the
 * pairs, until no frame moves, then cuts them; and again, with each device's process state
 * thrown away in between, until a round changes nothing. With a [budget], each stream of the
 * first rounds is cut after that many messages. Gives the streams the budget cut.
 */
internal fun settle(
    devices: List<SyncDevice>,
    order: (List<Pair<SyncDevice, SyncDevice>>) -> List<Pair<SyncDevice, SyncDevice>> = { it },
    budget: Int? = null,
    rounds: Int = 12,
): Int = runBlocking {
    var cuts = 0
    val pairs = devices.flatMapIndexed { i, a -> devices.drop(i + 1).map { b -> a to b } }
    repeat(rounds) { round ->
        val before = devices.map { it.synced() }
        val counter = AtomicLong()
        val cutting = budget != null && round < rounds / 2
        val links = order(pairs).map { (a, b) -> link(a, b, counter, if (cutting) budget else null) }
        awaitQuiet(counter, *links.toTypedArray())
        cuts += links.count { it.link.wasCut }
        links.forEach { running -> running.link.cut() }
        links.flatMap { it.jobs }.forEach { it.cancelAndJoin() }
        devices.forEach { it.restart() }
        if (!cutting && devices.map { it.synced() } == before) return@runBlocking cuts
    }
    error("The devices did not settle in $rounds rounds.")
}

/** TEST ONLY: [devices] hold and show the same: their [SyncDevice.synced] are equal. */
internal fun assertSynced(vararg devices: SyncDevice) {
    val first = devices.first()
    devices.drop(1).forEach { other ->
        val a = first.synced()
        val b = other.synced()
        a.keys.forEach { key -> assertEquals(a[key], b[key], "$first and $other differ in $key.") }
    }
}

// ---------------------------------------------------------------------------- by hand

/** TEST ONLY: what [from] hands [to] now, as bundles: by [to]'s ends toward [from]. */
internal fun handOverByHand(
    from: SyncDevice,
    to: SyncDevice,
    peerAsks: List<Ask> = emptyList(),
): NativeHandOverMade {
    val ends = to.locked { NativeHanding(to.primitives).view(it, to.accountId, from.device, to.now) }?.ends
    return from.offerTo(to.device, ends, peerAsks)
}

/** TEST ONLY: what [this] device's ends toward [peer] show it holds. */
internal fun SyncDevice.endsToward(peer: SyncDevice): Ends =
    checkNotNull(locked { NativeHanding(primitives).view(it, accountId, peer.device, now) }).ends

/** One unlimited slice of the current state, without a statement scheduler. */
internal fun SyncDevice.offerTo(
    peer: Id,
    ends: Ends?,
    asks: List<Ask> = emptyList(),
): NativeHandOverMade = locked { database ->
    val handing = NativeHanding(primitives)
    val seen = PeerHas()
    val plan = checkNotNull(handing.plan(database, accountId, peer, ends, emptySet(), seen))
    checkNotNull(
        handing.slice(database, accountId, plan, Int.MAX_VALUE, asks, seen, headerLimit = Int.MAX_VALUE),
    )
}

/**
 * TEST ONLY: [block] under the lock of [this] device, with what lets an arrival take a removal;
 * it waits for the writers the removal cancelled after the lock, as an operation does.
 */
internal fun <T> SyncDevice.lockedTakingRemovals(block: (Database, NativeRemovals) -> T): T = runBlocking {
    sessions.takingRemovals { removals -> manager.mutate("test") { block(it, removals) }.bind() }
}

/**
 * TEST ONLY: what lets an arrival take a removal on [database], where no session runs: there is
 * no writer to cancel, nor to wait for.
 */
internal fun noSessionRemovals(database: Database): NativeRemovals =
    NativeSessions(SerializedTestDatabaseManager(database), testNativeCrypto, Clock.System).let(::NativeRemovals)

/** TEST ONLY: [to] takes [bundle] from [from], under its lock. */
internal fun takeByHand(
    to: SyncDevice,
    from: SyncDevice,
    bundle: Bundle,
    asked: Set<Ask> = emptySet(),
): NativeArrivalAnswer.Taken {
    val arrivals = NativeArrivals(to.primitives, limits = to.intakeLimits, snapshots = to.snapshots)
    val read = arrivals.read(bundle)
    val answer = runBlocking {
        to.sessions.takingRemovals { removals ->
            to.manager.mutate("test") { arrivals.takeIn(it, to.accountId, from.device, read, asked, to.now, removals) }
                .bind()
        }
    }
    to.checkAgainstRebuild()
    return assertIs<NativeArrivalAnswer.Taken>(answer)
}

/** [count] headers nobody holds, which an item of the account's collection names: [this] lacks them. */
internal fun SyncDevice.lackHeaders(
    count: Int,
    item: ByteArray = ByteArray(32) { 9 },
): List<Id> {
    val sql = "SELECT DISTINCT hex(collection) FROM nativeKey WHERE accountId = ?"
    val collection = Id.parseHex(rows(sql, 1).first()).toByteArray()
    val missing = (0 until count).map { n ->
        Id.of(ByteArray(32) { i -> if (i < 4) (n shr (8 * i)).toByte() else 7 })
    }
    locked { db ->
        db.transaction {
            missing.forEach { entry ->
                db.nativeAskQueries.insert(accountId, collection, item, "header", entry.toByteArray())
            }
        }
    }
    return missing
}

internal val SyncDevice.downloadSettings: NativeAttachmentDownloadSettings
    get() = NativeAttachmentDownloadSettings(manager, testNativeCrypto, sessions)
