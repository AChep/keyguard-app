@file:Suppress("TooManyFunctions") // The devices of a pairing, their persons, and what the tests compare.

package com.artemchep.keyguard.provider.nativeaccount.pairing

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAppLinkThisDevice
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.p2psync.enroll.DisplayMode
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.keyguard.session.realTime
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.keyguard.transport.ClosableKeyguardRelayConnector
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardIceServers
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.RelayDialer
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.keyguard.transport.RelayError
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkConnection
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkNetwork
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noBackups
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.Frame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal const val PASSWORD_A = "the app password of A"

internal const val PASSWORD_B = "the app password of B"

/** TEST ONLY: short waits, so a code that is never used expires in seconds. */
internal val TEST_PAIRING_TIMINGS = NativePairingTimings(
    codeLifetimeMs = 30_000L,
    lingerMs = 3_000L,
    retryMs = 200L,
)

/** TEST ONLY: the wrapping of the tests, with no hardware key. */
internal val testWrapping = NativeKeyWrapping(NoNativeHardwareKey())

/** No ICE servers: the tests connect over relay forwarding. */
private val pairingHttpClient: HttpClient by lazy {
    HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })
}

/**
 * TEST ONLY: each pairing's connection is a WebSocket of its own to the [relay], through its real
 * socket path. [onOpen] runs before the handshake and [onClose] after the connector closes.
 */
internal class PairingNetwork(
    private val relay: TestRelay,
    private val onOpen: () -> Unit = {},
    private val onClose: () -> Unit = {},
) : NativeLinkNetwork {
    /** The connections opened so far. */
    val opened = AtomicInteger(0)

    var accepts: (RelayEndpoint) -> Boolean = { true }

    var beforeForward: suspend (ByteArray) -> Boolean = { true }

    /** Sees each frame the relay hands a connection opened after it was set, in order. */
    var beforeDeliver: suspend (Frame) -> Unit = {}

    /** Runs before the relay answers the close of a connection opened after it was set. */
    var beforeClose: suspend () -> Unit = {}

    /** The connectors of the connections opened so far. */
    private val connectors = java.util.Collections.synchronizedList(mutableListOf<ClosableKeyguardRelayConnector>())

    /** The connector of the last connection opened. */
    fun lastConnector(): ClosableKeyguardRelayConnector = synchronized(connectors) { connectors.last() }

    override fun open(
        accountId: String,
        unlocked: Job,
    ): NativeLinkConnection {
        opened.incrementAndGet()
        onOpen()
        val wire = TestRelayWire(relay).also {
            it.beforeForward = beforeForward
            it.beforeDeliver = beforeDeliver
            it.beforeClose = beforeClose
        }
        val connector = ClosableKeyguardRelayConnector(
            dialerOf = { if (accepts(it)) wire else RelayDialer { RelayError.Unauthorized } },
            parent = unlocked,
        )
        connectors += connector
        return NativeLinkConnection(
            relayConnector = connector,
            iceServers = KeyguardIceServers(pairingHttpClient),
            onClose = {
                connector.close()
                onClose()
            },
        )
    }

    /** Closes every connection opened so far, as a network that went away would. */
    fun closeAll() {
        synchronized(connectors) { connectors.toList() }.forEach { it.close() }
    }
}

internal class PairingPurchase(initial: Premium) : GetPurchased {
    val status = MutableStateFlow(initial)

    override fun invoke() = status
}

internal val pairingPurchase = PairingPurchase(Premium.PURCHASED)

internal val pairingAccounts = object : GetAccounts {
    override fun invoke() = flowOf(emptyList<DAccount>())
}

internal val pairingDevice = object : GetAppLinkThisDevice {
    override fun invoke() = flowOf(DAppLinkThisDevice("", P2pNetwork()))
}

internal fun pairingCleanup(db: VaultDatabaseManager) =
    NativeAccountCleanup(db, FileServiceImpl(), NoNativeHardwareKey(), testNativeBlobStore(db))

/** TEST ONLY: the pairings of one vault, on the [relay]. */
@Suppress("LongParameterList") // A vault's pairings, and what a test sets of them.
internal fun testPairings(
    db: VaultDatabaseManager,
    clock: Clock,
    changed: NativeAccountChanged,
    relay: TestRelay,
    timings: NativePairingTimings = TEST_PAIRING_TIMINGS,
    sessions: NativeSessions? = changed as? NativeSessions,
    getPurchased: GetPurchased = pairingPurchase,
    getAccounts: GetAccounts = pairingAccounts,
    crypto: NativeAccountCrypto = testNativeCrypto,
    network: NativeLinkNetwork = PairingNetwork(relay),
    transportFactory: KeyguardTransportFactory = KeyguardTransportFactory.RelayOnly,
    /** Ends as the vault locks; by default, never. */
    unlocked: Job = Job(),
    settings: GetAppLinkThisDevice = pairingDevice,
): NativeAccountPairings {
    val cryptoGenerator = NativeCryptoGenerator()
    return NativeAccountPairings(
        db = db,
        crypto = crypto,
        enrolment = if (crypto === testNativeCrypto) testEnrolment else NativeDeviceEnrolment(crypto, testWrapping),
        wrapping = testWrapping,
        changed = changed,
        network = network,
        unlocked = unlocked,
        transportFactory = transportFactory,
        cryptoGenerator = cryptoGenerator,
        cipherEncryptor = NativeCipherEncryptor(cryptoGenerator, Base64ServiceImpl()),
        clock = clock,
        timings = timings,
        cleanup = pairingCleanup(db),
        sessions = sessions ?: NativeSessions(db, crypto, clock),
        getPurchased = getPurchased,
        getAccounts = getAccounts,
        getAppLinkThisDevice = settings,
    )
}

/** TEST ONLY: the first device of a new account, private by default, its person's seed wrapped under [PASSWORD_A]. */
internal fun showingDevice(
    name: String = "A",
    type: AccountType = AccountType.Private,
    driver: SqlDriver = openDriver(),
): SyncDevice {
    val account = newTestNativeAccount(password = PASSWORD_A, type = type, driver = driver)
    return SyncDevice(
        name = name,
        driver = account.driver,
        database = account.database,
        token = account.token,
        personSeed = account.draft.secrets.personSigningSeed.copyOf(),
        sealingSecret = account.draft.secrets.sealingSecret.copyOf(),
    )
}

/** TEST ONLY: the statements [device] holds, by id. */
internal fun SyncDevice.statementIds(): Set<Id> = locked { store().statements().statements.keys }

/** TEST ONLY: the `deviceAdd` statements [device] holds. */
internal fun SyncDevice.deviceAdds(): Set<Id> = locked { database ->
    NativeAccountStore(database, token, primitives).statements().statements.values
        .filterIsInstance<DeviceAdd>()
        .mapTo(HashSet()) { it.id }
}

/**
 * TEST ONLY: a vault with no account yet, on a real database of its own, that reads codes. After
 * a pairing it holds the account; [device] then gives it as a [SyncDevice] on the same database.
 */
internal class ReadingVault(
    val name: String,
    relay: TestRelay,
    timings: NativePairingTimings = TEST_PAIRING_TIMINGS,
    getPurchased: GetPurchased = pairingPurchase,
    getAccounts: GetAccounts = pairingAccounts,
    /** The crypto of its pairings, whose random draws a test may record. */
    crypto: NativeAccountCrypto = testNativeCrypto,
    /** Runs as its pairing opens its connection: after it stored its keys, before the handshake. */
    onOpen: () -> Unit = {},
    /** Runs as its pairing closes its connection, after the connector closed. */
    onClose: () -> Unit = {},
    /** Runs after each change its pairing makes under the lock, with the change's tag. */
    afterMutate: suspend (String) -> Unit = {},
    /** The transports its app races, as the app's root binds them. */
    transportFactory: KeyguardTransportFactory = KeyguardTransportFactory.RelayOnly,
    /** Ends as its vault locks; by default, never. */
    unlocked: Job = Job(),
    val driver: SqlDriver = openDriver().also { Database.Schema.create(it) },
) {
    val database: Database = createUploadTestDatabase(driver)
    private val serialized = SerializedTestDatabaseManager(database)
    val manager: VaultDatabaseManager = object : VaultDatabaseManager by serialized {
        override fun <T> mutate(
            tag: String,
            block: suspend (Database) -> T,
        ) = ioEffect {
            serialized.mutate(tag, block).bind().also { afterMutate(tag) }
        }
    }

    /** The network of its pairings. */
    val network = PairingNetwork(relay, onOpen, onClose)

    var now: Instant = TEST_NOW
    val clock = object : Clock {
        override fun now(): Instant = now.also { now += 1.milliseconds }
    }

    /** The sessions of its pairings: what a removal of its account tells. */
    val sessions = NativeSessions(manager, crypto, clock)

    var savedNetwork = P2pNetwork()

    val pairings = testPairings(
        settings = object : GetAppLinkThisDevice {
            override fun invoke() = flowOf(DAppLinkThisDevice("", savedNetwork))
        },
        db = manager,
        clock = clock,
        changed = { },
        relay = relay,
        timings = timings,
        sessions = sessions,
        getPurchased = getPurchased,
        getAccounts = getAccounts,
        crypto = crypto,
        network = network,
        transportFactory = transportFactory,
        unlocked = unlocked,
    )

    fun tokens(): List<NativeAccountToken> = database.accountQueries.get().executeAsList()
        .mapNotNull { it.data_ as? NativeAccountToken }

    /** The account this vault holds, as a device of the sync tests; its seed opens with [PASSWORD_B]. */
    fun device(): SyncDevice {
        val token = tokens().single()
        val seed = checkNotNull(testWrapping.openSigningSeed(token, PASSWORD_B)) { "The seed does not open." }
        return SyncDevice(
            name = name,
            driver = driver,
            database = database,
            token = token,
            personSeed = seed.secret.copyOf(),
            sealingSecret = Base64.decode(token.sealingSecret),
        ).also {
            seed.close()
            it.now = now
        }
    }

    override fun toString(): String = name
}

/**
 * TEST ONLY: confirms the digits of [verify] as the person at [this] does: typed on the device
 * that showed the code, approved on the one that read it.
 */
internal fun KeyguardPairing.confirmDigits(verify: EnrollmentStep.Verify) {
    when (verify.display) {
        DisplayMode.DISPLAYER -> enterDigits(verify.sas)
        DisplayMode.SCANNER -> approve()
    }
}

/** TEST ONLY: the person at a device, who confirms the digits, or says they differ. */
internal fun CoroutineScope.person(
    pairing: KeyguardPairing,
    confirm: Boolean = true,
): Job = launch {
    val verify = pairing.step.filterIsInstance<EnrollmentStep.Verify>().first()
    if (confirm) pairing.confirmDigits(verify) else pairing.reject()
}

/** TEST ONLY: the person at a device who, once the digits show, lets [first] happen, then confirms them. */
internal fun CoroutineScope.personAfter(
    pairing: KeyguardPairing,
    first: () -> Unit,
): Job = launch {
    val verify = pairing.step.filterIsInstance<EnrollmentStep.Verify>().first()
    first()
    pairing.confirmDigits(verify)
}

/** TEST ONLY: a password prompt that answers [answers] in turn, the last again and again, and counts the asks. */
internal class ScriptedPassword(
    private vararg val answers: String?,
    private val before: suspend (Int) -> Unit = {},
) {
    val asked = AtomicInteger(0)

    val prompt: KeyguardPasswordPrompt = {
        val index = asked.getAndIncrement()
        before(index)
        answers[minOf(index, answers.size - 1)]
    }
}

/** A prompt that stays open until its pairing dismisses it. */
internal class WaitingPassword {
    private val opened = CompletableDeferred<Unit>()
    private val dismissed = CompletableDeferred<Unit>()
    val password = ScriptedPassword(PASSWORD_A) {
        opened.complete(Unit)
        try {
            awaitCancellation()
        } finally {
            dismissed.complete(Unit)
        }
    }

    suspend fun awaitOpen() = withTimeout(PAIRING_TIMEOUT) { opened.await() }

    suspend fun awaitDismissed() = withTimeout(PAIRING_TIMEOUT) { dismissed.await() }
}

/** TEST ONLY: the last step of [this], [EnrollmentStep.Done] or [EnrollmentStep.Failed]. */
internal suspend fun KeyguardPairing.awaitEnd(): EnrollmentStep = withTimeout(PAIRING_TIMEOUT) {
    step.first { it is EnrollmentStep.Done || it is EnrollmentStep.Failed }
}

/** TEST ONLY: the digits [this] checks. */
internal suspend fun KeyguardPairing.awaitVerify(): EnrollmentStep.Verify = withTimeout(PAIRING_TIMEOUT) {
    step.filterIsInstance<EnrollmentStep.Verify>().first()
}

/** TEST ONLY: the code [this] shows. */
internal suspend fun KeyguardPairing.awaitCode(): String = withTimeout(PAIRING_TIMEOUT) {
    step.filterIsInstance<EnrollmentStep.ShowCode>().first().code
}

internal val PAIRING_TIMEOUT = 60.seconds

/** TEST ONLY: runs [block] with a relay, and a scope for the pairings, in real time. */
internal inline fun pairingTest(crossinline block: suspend (TestRelay, CoroutineScope) -> Unit) = realTime {
    val relay = TestRelay()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
        block(relay, scope)
    } finally {
        scope.cancel()
    }
}

/** TEST ONLY: checks that [pairing] ends because its device has no purchase for the hosted relay. */
internal suspend fun assertPremiumRequired(pairing: KeyguardPairing) {
    val failed = assertIs<EnrollmentStep.Failed>(pairing.awaitEnd())
    assertEquals(KeyguardPairingError.RELAY_PREMIUM_REQUIRED, failed.reason)
}

/** TEST ONLY: checks that [b] holds nothing of a pairing: no account, no keys, no row of a native table. */
internal fun assertNothingOn(b: ReadingVault) {
    assertEquals(emptyList(), b.tokens(), "$b")
    listOf("account", "nativeStatement", "nativeAccountState", "nativePeer").forEach {
        assertEquals(0L, b.driver.count(it), "$b: $it")
    }
}

/**
 * TEST ONLY: `true` if any value of any table of [driver] holds [secret]: its bytes, or its
 * base64 in text.
 */
internal fun SqlDriver.holds(secret: ByteArray): Boolean {
    val hex = secret.toHexString().uppercase()
    val base64 = Base64.encode(secret)
    return tables().any { table ->
        columns(table).any { column ->
            strings("""SELECT hex("$column"), CAST("$column" AS TEXT) FROM "$table"""", 2).any { row ->
                row[0]?.contains(hex) == true || row[1]?.contains(base64) == true
            }
        }
    }
}

/** TEST ONLY: every value of every table of [driver], as hex, in one text: what a test searches for a secret. */
internal fun SqlDriver.dumpHex(): String = tables().joinToString("\n") { table ->
    columns(table).joinToString("\n") { column ->
        strings("""SELECT hex("$column") FROM "$table"""", 1).joinToString(",") { it[0].orEmpty() }
    }
}

/**
 * TEST ONLY: the crypto of the tests, which records a copy of every random draw of [size]
 * bytes: the secrets a pairing draws among them.
 */
internal class RecordingCrypto(private val size: Int = 32) : NativeAccountCrypto by testNativeCrypto {
    val draws: MutableList<ByteArray> = java.util.Collections.synchronizedList(mutableListOf())

    override fun randomBytes(size: Int): ByteArray = testNativeCrypto.randomBytes(size).also {
        if (size == this.size) draws += it.copyOf()
    }
}

/** Count the Ed25519 half of each statement signature on the joining device, including installation. */
internal class PairingChecksCrypto : NativeAccountCrypto by testNativeCrypto {
    private val signatures = java.util.Collections.synchronizedList(mutableListOf<ByteArray>())

    override fun ed25519Verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        signatures += signature.copyOf()
        return testNativeCrypto.ed25519Verify(publicKey, message, signature)
    }

    fun checksOf(
        source: SyncDevice,
        id: Id,
    ): List<Int> {
        val bytes = source.locked { checkNotNull(source.store().statementBytes(id)) }
        val statement = (Statements(source.primitives).read(bytes) as Read.Ok).value
        return listOfNotNull(statement.signature, statement.deviceSignature).map { signature ->
            val both = signature.toByteArray()
            signatures.count { it.contentEquals(both.copyOf(it.size)) }
        }
    }
}

/** TEST ONLY: how many rows [table] of [driver] has. */
internal fun SqlDriver.count(table: String): Long = strings("SELECT count(*) FROM \"$table\"", 1)
    .single()[0]!!.toLong()

private fun SqlDriver.tables(): List<String> =
    strings("SELECT name FROM sqlite_master WHERE type = 'table'", 1).mapNotNull { it[0] }

private fun SqlDriver.columns(table: String): List<String> =
    strings("SELECT name FROM pragma_table_info('$table')", 1).mapNotNull { it[0] }

private fun SqlDriver.strings(
    sql: String,
    columns: Int,
): List<List<String?>> = executeQuery(
    identifier = null,
    sql = sql,
    mapper = { cursor ->
        val rows = mutableListOf<List<String?>>()
        while (cursor.next().value) {
            rows += (0 until columns).map { cursor.getString(it) }
        }
        QueryResult.Value(rows)
    },
    parameters = 0,
).value

/** TEST ONLY: no upload is pending. */
private object NoPendingUploads : com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadGarbageCollector {
    override fun invoke(accountId: String) = com.artemchep.keyguard.common.io.ioUnit()

    override fun purge(accountId: String) = com.artemchep.keyguard.common.io.ioUnit()
}

/** TEST ONLY: no attachment is kept offline. */
private object NoOfflineAttachments :
    com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler {
    override fun launch(scope: kotlinx.coroutines.CoroutineScope): kotlinx.coroutines.Job =
        error("Not used by this test")

    override fun reconcile(
        accountId: String?,
        resetAttempts: Boolean,
    ) = com.artemchep.keyguard.common.io.ioUnit()

    override fun purge(accountId: String) = com.artemchep.keyguard.common.io.ioUnit()
}

/**
 * TEST ONLY: the app's removal of an account from the vault of [manager], as the account screen
 * runs it, telling the pairings that [sessions] knows of.
 */
internal fun removeAccountUseCase(
    manager: VaultDatabaseManager,
    sessions: NativeSessions,
): com.artemchep.keyguard.provider.bitwarden.usecase.RemoveAccountByIdImpl {
    val blobs = com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore(
        manager,
        kotlin.io.path.createTempDirectory("native-removal-blobs"),
    )
    return com.artemchep.keyguard.provider.bitwarden.usecase.RemoveAccountByIdImpl(
        db = manager,
        fileService = com.artemchep.keyguard.common.service.file.FileServiceImpl(),
        backups = noBackups(),
        watchdog = com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestWatchdog,
        markBackupAsDirty = com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestMarkBackupAsDirty,
        pendingUploadGarbageCollector = NoPendingUploads,
        offlineAttachmentReconciler = NoOfflineAttachments,
        nativeAccountCleanup = com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup(
            manager,
            com.artemchep.keyguard.common.service.file.FileServiceImpl(),
            NoNativeHardwareKey(),
            blobs,
        ),
        nativeSessions = sessions,
    )
}

/** Fail the peer's first database write after the joining device commits its account. */
internal class FailedFinalWrite(
    private val host: SyncDevice,
    private val guest: ReadingVault,
) : VaultDatabaseManager by host.manager {
    var injected = false
        private set

    override fun <T> mutate(
        tag: String,
        block: suspend (Database) -> T,
    ) = ioEffect {
        if (!injected && guest.tokens().isNotEmpty()) {
            injected = true
            throw java.io.IOException("Synthetic failure of peer write after install")
        }
        host.manager.mutate(tag, block).bind()
    }
}
