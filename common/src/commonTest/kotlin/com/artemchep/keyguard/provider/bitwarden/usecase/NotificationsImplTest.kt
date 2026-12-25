package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.ioUnit
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.service.authrequest.AuthRequestRepository
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.directorywatcher.FileWatchEvent
import com.artemchep.keyguard.common.service.directorywatcher.FileWatcherService
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.service.id.IdRepository
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.DeviceIdUseCase
import com.artemchep.keyguard.common.usecase.QueueSyncAll
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.platform.LocalPath
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.provider.bitwarden.usecase.notifications.NotificationsHubTokenProvider
import com.artemchep.keyguard.provider.bitwarden.usecase.notifications.TestConnectivityService
import com.artemchep.keyguard.provider.bitwarden.usecase.notifications.TestHubConnector
import com.artemchep.keyguard.provider.bitwarden.usecase.notifications.TestHubSession
import com.artemchep.keyguard.provider.bitwarden.usecase.notifications.testPolicy
import com.artemchep.keyguard.provider.bitwarden.usecase.notifications.withAccessToken
import com.artemchep.keyguard.test.LogEntry
import com.artemchep.keyguard.test.RecordingLogRepository
import com.artemchep.keyguard.test.createBitwardenToken
import com.artemchep.keyguard.test.createNativeAccountToken
import com.artemchep.keyguard.util.signalr.HubConnectionHttpException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsImplTest {
    @Test
    fun `keepass watcher receives bookmark and debounces changes without syncing initialization`() = runTest {
        withWorker {
            tokenRepository.set(listOf(keepassToken(accessToken = "bookmark")))
            runCurrent()
            val subscription = fileWatcherService.subscriptions.single()
            assertEquals("file:///tmp/account-1.kdbx", subscription.uri)
            assertEquals(FileAccessToken("bookmark"), subscription.accessToken)

            subscription.send(FileWatchEvent.Kind.INITIALIZED)
            runCurrent()
            advanceTimeBy(1_001L)
            runCurrent()
            assertTrue(queueSyncById.accounts.isEmpty())

            subscription.send(FileWatchEvent.Kind.MODIFIED)
            runCurrent()
            advanceTimeBy(600L)
            subscription.send(FileWatchEvent.Kind.DELETED)
            subscription.send(FileWatchEvent.Kind.CREATED)
            runCurrent()
            advanceTimeBy(999L)
            runCurrent()
            assertTrue(queueSyncById.accounts.isEmpty())

            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf(AccountId("account-1")), queueSyncById.accounts)
        }
    }

    @Test
    fun `cancelling worker cancels active keepass watcher and pending sync`() = runTest {
        withWorker {
            tokenRepository.set(listOf(keepassToken()))
            runCurrent()
            val subscription = fileWatcherService.subscriptions.single()
            assertEquals(null, subscription.accessToken)
            subscription.send(FileWatchEvent.Kind.MODIFIED)
            runCurrent()

            workerJob.cancelAndJoin()
            assertTrue(subscription.cancelled)
            advanceTimeBy(2_000L)
            runCurrent()
            assertTrue(queueSyncById.accounts.isEmpty())
        }
    }

    @Test
    fun `changing a keepass bookmark or uri replaces its watcher`() = runTest {
        withWorker {
            tokenRepository.set(listOf(keepassToken(accessToken = "first-bookmark")))
            runCurrent()
            val original = fileWatcherService.subscriptions.single()

            tokenRepository.set(listOf(keepassToken(accessToken = "renewed-bookmark")))
            runCurrent()
            assertTrue(original.cancelled)
            val renewed = fileWatcherService.subscriptions.last()
            assertEquals(FileAccessToken("renewed-bookmark"), renewed.accessToken)

            val movedUri = "file:///tmp/moved.kdbx"
            tokenRepository.set(listOf(keepassToken(uri = movedUri, accessToken = "renewed-bookmark")))
            runCurrent()
            assertTrue(renewed.cancelled)
            val moved = fileWatcherService.subscriptions.last()
            assertEquals(movedUri, moved.uri)
            assertFalse(moved.cancelled)
            assertEquals(3, fileWatcherService.subscriptions.size)

            moved.send(FileWatchEvent.Kind.MODIFIED)
            runCurrent()
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf(AccountId("account-1")), queueSyncById.accounts)
        }
    }

    @Test
    fun `removing a keepass account cancels its watcher after the removal grace period`() = runTest {
        withWorker {
            tokenRepository.set(listOf(keepassToken()))
            runCurrent()
            val subscription = fileWatcherService.subscriptions.single()
            tokenRepository.set(emptyList())
            runCurrent()

            advanceTimeBy(4_999L)
            runCurrent()
            assertFalse(subscription.cancelled)
            advanceTimeBy(1L)
            runCurrent()
            assertTrue(subscription.cancelled)
        }
    }

    @Test
    fun `an account returning during removal grace keeps the original watcher`() = runTest {
        withWorker {
            val token = keepassToken()
            tokenRepository.set(listOf(token))
            runCurrent()
            val subscription = fileWatcherService.subscriptions.single()
            tokenRepository.set(emptyList())
            runCurrent()
            advanceTimeBy(2_000L)

            tokenRepository.set(listOf(token))
            runCurrent()
            advanceTimeBy(5_000L)
            runCurrent()
            assertFalse(subscription.cancelled)
            assertEquals(1, fileWatcherService.subscriptions.size)
        }
    }

    @Test
    fun `a bitwarden token change keeps the hub connection`() = runTest {
        withWorker {
            tokenRepository.set(listOf(createBitwardenToken(accessToken = "first")))
            runCurrent()
            assertEquals(1, hubConnector.sessions.size)

            tokenRepository.set(listOf(createBitwardenToken(accessToken = "second")))
            runCurrent()
            advanceTimeBy(10.minutes)
            runCurrent()
            assertEquals(1, hubConnector.sessions.size)
            assertFalse(hubConnector.sessions.single().closed)
        }
    }

    @Test
    fun `a bitwarden server change reconnects the hub`() = runTest {
        withWorker {
            tokenRepository.set(listOf(createBitwardenToken()))
            runCurrent()
            val original = hubConnector.sessions.single()

            val movedUrl = "https://moved.example.com"
            tokenRepository.set(listOf(createBitwardenToken(baseUrl = movedUrl)))
            runCurrent()
            assertTrue(original.closed)
            assertEquals(2, hubConnector.sessions.size)
            val moved = hubConnector.sessions.last()
            assertEquals(movedUrl, moved.user.env.baseUrl)
            assertFalse(moved.closed)
        }
    }

    @Test
    fun `a bitwarden hub that answers 401 forever refreshes once and logs one warning`() = runTest {
        withWorker(
            hubSession = {
                throw HubConnectionHttpException(HttpStatusCode.Unauthorized, "Unauthorized")
            },
        ) {
            tokenRepository.set(listOf(createBitwardenToken()))
            advanceTimeBy(1.hours)
            runCurrent()

            // The token write of the refresh does not restart
            // the job, so the backoff keeps growing.
            assertEquals(1, forcedRefreshes.size)
            val account = tokenRepository.getById(AccountId("account-1")).bind()
            assertEquals(forcedRefreshes.single(), account)
            assertEquals(6, hubConnector.sessions.size)
            assertEquals(
                listOf(
                    LogEntry(
                        tag = "Notifications",
                        message = "Hub unavailable (Unauthorized, HTTP 401), retrying in 1s",
                        level = LogLevel.WARNING,
                    ),
                ),
                logRepository.entries,
            )
        }
    }

    @Test
    fun `a bitwarden hub that reconnects after failing logs the failure and the reconnect`() = runTest {
        withWorker(
            hubSession = {
                if (index < 2) {
                    throw HubConnectionHttpException(HttpStatusCode.Forbidden, "Forbidden")
                }
                connected()
                awaitCancellation()
            },
        ) {
            tokenRepository.set(listOf(createBitwardenToken()))
            advanceTimeBy(5.minutes + 10.minutes)
            runCurrent()

            assertEquals(3, hubConnector.sessions.size)
            val forbidden = "Hub unavailable (Rejected, HTTP 403), retrying in 5m: HubConnectionHttpException"
            assertEquals(
                listOf(
                    LogLevel.WARNING to forbidden,
                    LogLevel.INFO to "Hub reconnected",
                ),
                logRepository.entries.map { it.level to it.message },
            )
        }
    }

    @Test
    fun `bitwarden hub messages and reconnects queue a sync`() = runTest {
        withWorker(
            hubSession = {
                connected()
                if (index == 0) {
                    message("cipher changed")
                    delay(2.minutes)
                } else {
                    awaitCancellation()
                }
            },
        ) {
            tokenRepository.set(listOf(createBitwardenToken()))
            runCurrent()
            assertEquals(listOf(AccountId("account-1")), queueSyncById.accounts)

            advanceTimeBy(2.minutes + 1.seconds)
            runCurrent()
            assertEquals(2, hubConnector.sessions.size)
            assertEquals(List(2) { AccountId("account-1") }, queueSyncById.accounts)
        }
    }

    @Test
    fun `a native account starts no job`() = runTest {
        withWorker {
            tokenRepository.set(listOf(createNativeAccountToken(id = "native"), keepassToken()))
            runCurrent()
            val subscription = fileWatcherService.subscriptions.single()
            assertEquals("file:///tmp/account-1.kdbx", subscription.uri)

            tokenRepository.set(listOf(keepassToken()))
            runCurrent()
            advanceTimeBy(5_000L)
            runCurrent()
            assertFalse(subscription.cancelled)
            assertTrue(queueSyncById.accounts.isEmpty())
        }
    }

    private fun keepassToken(
        uri: String = "file:///tmp/account-1.kdbx",
        accessToken: String? = null,
    ) = KeePassToken(
        id = "account-1",
        key = KeePassToken.Key(
            passwordBase64 = "password",
        ),
        database = KeePassToken.Database(
            fileName = "account-1.kdbx",
            location = FileLocation.Local(
                uri = uri,
                accessToken = accessToken,
                displayName = "account-1.kdbx",
            ),
        ),
    )
}

private class NotificationsFixture(
    scope: TestScope,
    hubSession: suspend TestHubSession.() -> Unit,
) {
    val tokenRepository = TestServiceTokenRepository()
    val logRepository = RecordingLogRepository()
    val fileWatcherService = TestFileWatcherService()
    val queueSyncById = RecordingQueueSyncById()
    val hubConnector = TestHubConnector(scope.testScheduler, hubSession)

    /** Each forced refresh writes a new access token to the account row. */
    val forcedRefreshes = mutableListOf<BitwardenToken>()
    val httpClient = HttpClient(MockEngine { respondOk() })
    val workerJob: Job = NotificationsImpl(
        tokenRepository = tokenRepository,
        logRepository = logRepository,
        deviceIdUseCase = DeviceIdUseCase(NoopIdRepository),
        base64Service = Base64ServiceImpl(),
        connectivityService = TestConnectivityService(),
        fileWatcherService = fileWatcherService,
        json = Json.Default,
        httpClientProvider = BitwardenHttpClientProvider { httpClient },
        db = UnusedVaultDatabaseManager,
        queueSyncById = queueSyncById,
        queueSyncAll = NoopQueueSyncAll,
        authRequestRepository = NoopAuthRequestRepository,
        hubConnector = hubConnector,
        hubTokenProvider = NotificationsHubTokenProvider { user, force ->
            if (force) {
                val refreshed = user.withAccessToken("refreshed-${forcedRefreshes.size + 1}")
                forcedRefreshes += refreshed
                tokenRepository.put(refreshed).bind()
                refreshed
            } else {
                user
            }
        },
        hubPolicyFactory = ::testPolicy,
        hubTimeSource = scope.testScheduler.timeSource,
    ).launch(scope.backgroundScope)
}

private suspend fun TestScope.withWorker(
    hubSession: suspend TestHubSession.() -> Unit = {
        connected()
        awaitCancellation()
    },
    block: suspend NotificationsFixture.() -> Unit,
) {
    val fixture = NotificationsFixture(this, hubSession)
    try {
        fixture.block()
    } finally {
        fixture.workerJob.cancelAndJoin()
        fixture.httpClient.close()
    }
}

private class TestServiceTokenRepository : ServiceTokenRepository {
    private val tokens = MutableStateFlow<List<ServiceToken>>(emptyList())

    fun set(tokens: List<ServiceToken>) {
        this.tokens.value = tokens
    }

    override fun get(): Flow<List<ServiceToken>> = tokens

    override fun getById(id: AccountId): IO<ServiceToken?> = ioEffect {
        tokens.value.firstOrNull { it.id == id.id }
    }

    override fun put(model: ServiceToken): IO<Unit> = ioEffect {
        val updatedTokens = tokens.value
            .filterNot { it.id == model.id }
            .plus(model)
        tokens.value = updatedTokens
    }
}

private class TestFileWatcherService : FileWatcherService {
    val subscriptions = mutableListOf<Subscription>()

    override fun fileChangedFlow(file: LocalPath): Flow<FileWatchEvent> =
        error("KeePass notifications must pass the URI and access token.")

    override fun uriChangedFlow(
        uri: String,
        accessToken: FileAccessToken?,
    ): Flow<FileWatchEvent> = flow {
        val subscription = Subscription(uri, accessToken)
        subscriptions += subscription
        try {
            emitAll(subscription.events.receiveAsFlow())
        } finally {
            subscription.cancelled = true
            subscription.events.cancel()
        }
    }

    class Subscription(
        val uri: String,
        val accessToken: FileAccessToken?,
    ) {
        val events = Channel<FileWatchEvent>(Channel.UNLIMITED)
        var cancelled = false

        fun send(kind: FileWatchEvent.Kind) {
            check(events.trySend(FileWatchEvent(LocalPath("/tmp/account-1.kdbx"), kind, null)).isSuccess)
        }
    }
}

private class RecordingQueueSyncById : QueueSyncById {
    val accounts = mutableListOf<AccountId>()

    override fun invoke(accountId: AccountId): IO<Unit> = ioEffect {
        accounts += accountId
    }
}

private object NoopQueueSyncAll : QueueSyncAll {
    override fun invoke(): IO<Unit> = ioUnit()
}

private object NoopAuthRequestRepository : AuthRequestRepository {
    override val state: StateFlow<Map<AccountId, Either<Throwable, List<DAuthRequest>>>> =
        MutableStateFlow(emptyMap())

    override fun observe(accountId: AccountId): Flow<Either<Throwable, List<DAuthRequest>>> =
        emptyFlow()

    override suspend fun refresh(accountId: AccountId): List<DAuthRequest> = emptyList()
}

private object NoopIdRepository : IdRepository {
    override fun put(id: String): IO<Unit> = ioUnit()

    override fun get(): IO<String> = ioEffect {
        "device-id"
    }
}

private object UnusedVaultDatabaseManager : VaultDatabaseManager {
    override fun get(): IO<Database> = ioEffect {
        error("Vault database is not used in this test.")
    }

    override fun <T> mutate(
        tag: String,
        block: suspend (Database) -> T,
    ): IO<T> = ioEffect {
        error("Vault database is not used in this test.")
    }

    override fun changePassword(newMasterKey: MasterKey): IO<Unit> = ioEffect {
        error("Vault database is not used in this test.")
    }
}
