package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.service.connectivity.ConnectivityService
import com.artemchep.keyguard.common.util.CodeException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.provider.bitwarden.api.NotificationsHubClosedException
import com.artemchep.keyguard.test.createBitwardenToken
import com.artemchep.keyguard.util.signalr.HubConnectionHttpException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsHubSupervisorTest {
    @Test
    fun `401 forever forces one refresh then backs off to the rejected cadence`() = runTest {
        val account = MutableStateFlow<BitwardenToken?>(createBitwardenToken())
        val forced = mutableListOf<Boolean>()
        val tokenProvider = NotificationsHubTokenProvider { user, force ->
            forced += force
            if (force) {
                // A refresh writes the new token to the account row.
                user.withAccessToken("refreshed")
                    .also { account.value = it }
            } else {
                user
            }
        }
        val connector = TestHubConnector(testScheduler) {
            throw HubConnectionHttpException(HttpStatusCode.Unauthorized, "Unauthorized")
        }

        val job = createSupervisor(
            connector = connector,
            account = account,
            tokenProvider = tokenProvider,
        ).launchIn(this)
        advanceTimeBy(2.hours)
        runCurrent()

        assertEquals(listOf(false, true), forced.take(2))
        assertEquals(1, forced.count { it })
        val expectedGaps = listOf(1.seconds, 5.minutes, 10.minutes) + List(6) { 15.minutes }
        assertEquals(expectedGaps, connector.starts.gaps())
        assertTrue(connector.sessions.drop(1).all { it.user.token?.accessToken == "refreshed" })
        assertTrue(job.isActive)
    }

    @Test
    fun `a failed forced refresh is not followed by another one`() = runTest {
        val forced = mutableListOf<Boolean>()
        val tokenProvider = NotificationsHubTokenProvider { user, force ->
            forced += force
            if (force) {
                throw CodeException(401)
            }
            user
        }
        val connector = TestHubConnector(testScheduler) {
            throw HubConnectionHttpException(HttpStatusCode.Unauthorized, "Unauthorized")
        }

        createSupervisor(
            connector = connector,
            tokenProvider = tokenProvider,
        ).launchIn(this)
        advanceTimeBy(1.hours)
        runCurrent()

        assertEquals(1, forced.count { it })
        // The connection attempts: before the refresh, then
        // after the rejected refresh at 1 s + 5 min.
        val expectedStarts = listOf(Duration.ZERO) +
                listOf(5.minutes, 15.minutes, 30.minutes, 45.minutes).map { it + 1.seconds }
        assertEquals(expectedStarts, connector.starts)
    }

    @Test
    fun `a forced refresh that fails without network is forced again`() = runTest {
        val account = MutableStateFlow<BitwardenToken?>(createBitwardenToken())
        val forced = mutableListOf<Boolean>()
        var refreshFailures = 0
        val tokenProvider = NotificationsHubTokenProvider { user, force ->
            forced += force
            when {
                !force -> user
                refreshFailures++ < 2 -> throw IOException("Network is unreachable")
                // A refresh writes the new token to the account row.
                else -> user.withAccessToken("refreshed")
                    .also { account.value = it }
            }
        }
        val connector = TestHubConnector(testScheduler) {
            if (user.token?.accessToken != "refreshed") {
                throw HubConnectionHttpException(HttpStatusCode.Unauthorized, "Unauthorized")
            }
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            account = account,
            tokenProvider = tokenProvider,
        ).launchIn(this)
        advanceTimeBy(1.minutes)
        runCurrent()

        assertEquals(listOf(false, true, true, true), forced)
        // The refresh fails at 1 s and 3 s, then goes
        // through at 7 s.
        assertEquals(listOf(Duration.ZERO, 7.seconds), connector.starts)
        assertEquals("refreshed", connector.sessions[1].user.token?.accessToken)
        assertFalse(connector.sessions[1].closed)
    }

    @Test
    fun `a session that keeps dropping after two seconds backs off further every time`() = runTest {
        var reconnected = 0
        val connector = TestHubConnector(testScheduler) {
            connected()
            delay(2.seconds)
            throw IOException("Connection reset")
        }

        createSupervisor(
            connector = connector,
            onReconnected = { reconnected++ },
        ).launchIn(this)
        advanceTimeBy(30.minutes)
        runCurrent()

        val delays = connector.starts
            .gaps()
            .map { it - 2.seconds }
        val expectedDelays = listOf(1, 2, 4, 8, 16, 32, 64, 128, 256, 300, 300)
            .map { it.seconds }
        assertEquals(expectedDelays, delays.take(expectedDelays.size))
        assertTrue(delays.all { it <= 5.minutes })
        assertEquals(connector.sessions.size - 1, reconnected)
    }

    @Test
    fun `a stable session that closes reconnects after a second`() = runTest {
        var reconnected = 0
        val connector = TestHubConnector(testScheduler) {
            connected()
            if (index == 0) {
                delay(2.minutes)
            } else {
                awaitCancellation()
            }
        }

        createSupervisor(
            connector = connector,
            onReconnected = { reconnected++ },
        ).launchIn(this)
        advanceTimeBy(10.minutes)
        runCurrent()

        assertEquals(listOf(Duration.ZERO, 2.minutes + 1.seconds), connector.starts)
        assertEquals(1, reconnected)
    }

    @Test
    fun `the connection of the first attempt does not catch up`() = runTest {
        var reconnected = 0
        val connector = TestHubConnector(testScheduler) {
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            onReconnected = { reconnected++ },
        ).launchIn(this)
        runCurrent()

        assertEquals(1, connector.sessions.size)
        assertEquals(0, reconnected)
    }

    @Test
    fun `the first connection after a failed attempt catches up`() = runTest {
        var reconnected = 0
        val connector = TestHubConnector(testScheduler) {
            if (index == 0) {
                throw IOException("Network is unreachable")
            }
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            onReconnected = { reconnected++ },
        ).launchIn(this)
        advanceTimeBy(10.seconds)
        runCurrent()

        assertEquals(listOf(Duration.ZERO, 1.seconds), connector.starts)
        assertEquals(1, reconnected)
    }

    @Test
    fun `a close that forbids reconnecting backs off as a rejection`() = runTest {
        val connector = TestHubConnector(testScheduler) {
            connected()
            throw NotificationsHubClosedException(
                error = null,
                allowReconnect = false,
            )
        }

        createSupervisor(
            connector = connector,
        ).launchIn(this)
        advanceTimeBy(50.minutes)
        runCurrent()

        assertEquals(
            listOf(5.minutes, 10.minutes, 15.minutes, 15.minutes),
            connector.starts.gaps(),
        )
    }

    @Test
    fun `a token refreshed elsewhere does not reconnect a connected session`() = runTest {
        val account = MutableStateFlow<BitwardenToken?>(createBitwardenToken())
        val connector = TestHubConnector(testScheduler) {
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            account = account,
        ).launchIn(this)
        runCurrent()
        account.value = createBitwardenToken(accessToken = "refreshed-elsewhere")
        runCurrent()
        advanceTimeBy(1.hours)
        runCurrent()

        assertEquals(1, connector.sessions.size)
        assertFalse(connector.sessions.single().closed)
    }

    @Test
    fun `no attempt starts until the account has a token`() = runTest {
        val account = MutableStateFlow<BitwardenToken?>(null)
        var tokenRequests = 0
        val connector = TestHubConnector(testScheduler) {
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            account = account,
            tokenProvider = NotificationsHubTokenProvider { user, _ ->
                tokenRequests++
                user
            },
        ).launchIn(this)
        advanceTimeBy(10.minutes)
        runCurrent()
        account.value = createBitwardenToken(accessToken = null)
        advanceTimeBy(10.minutes)
        runCurrent()
        assertEquals(0, tokenRequests)
        assertTrue(connector.sessions.isEmpty())

        account.value = createBitwardenToken()
        runCurrent()
        assertEquals(1, tokenRequests)
        assertEquals(listOf(20.minutes), connector.starts)
    }

    @Test
    fun `403 and 404 are retried at the rejected cadence forever`() = runTest {
        val connector = TestHubConnector(testScheduler) {
            val status = if (index % 2 == 0) HttpStatusCode.Forbidden else HttpStatusCode.NotFound
            throw HubConnectionHttpException(status, status.description)
        }

        val job = createSupervisor(
            connector = connector,
        ).launchIn(this)
        advanceTimeBy(2.hours + 50.minutes)
        runCurrent()

        val expectedGaps = listOf(5.minutes, 10.minutes) + List(10) { 15.minutes }
        assertEquals(expectedGaps, connector.starts.gaps())
        assertTrue(job.isActive)
    }

    @Test
    fun `a rejected wait ends early when the account changes`() = runTest {
        val account = MutableStateFlow<BitwardenToken?>(createBitwardenToken())
        val connector = TestHubConnector(testScheduler) {
            if (index == 0) {
                throw HubConnectionHttpException(HttpStatusCode.Forbidden, "Forbidden")
            }
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            account = account,
        ).launchIn(this)
        advanceTimeBy(1.minutes)
        runCurrent()
        assertEquals(1, connector.sessions.size)

        account.value = createBitwardenToken(accessToken = "signed-in-again")
        runCurrent()
        assertEquals(listOf(Duration.ZERO, 1.minutes), connector.starts)
        assertEquals("signed-in-again", connector.sessions[1].user.token?.accessToken)
    }

    @Test
    fun `a transient wait does not end early when the account changes`() = runTest {
        val account = MutableStateFlow<BitwardenToken?>(createBitwardenToken())
        val connector = TestHubConnector(testScheduler) {
            if (index < 9) {
                throw IOException("Connection reset")
            }
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            account = account,
        ).launchIn(this)
        // The 9th wait lasts 256 s.
        advanceTimeBy((1 + 2 + 4 + 8 + 16 + 32 + 64 + 128).seconds + 10.seconds)
        runCurrent()
        assertEquals(9, connector.sessions.size)

        account.value = createBitwardenToken(accessToken = "refreshed-elsewhere")
        runCurrent()
        assertEquals(9, connector.sessions.size)
    }

    @Test
    fun `no attempt starts while offline`() = runTest {
        val connectivity = TestConnectivityService(online = false)
        val connector = TestHubConnector(testScheduler) {
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            connectivity = connectivity,
        ).launchIn(this)
        advanceTimeBy(10.minutes)
        runCurrent()
        assertTrue(connector.sessions.isEmpty())

        connectivity.online.value = true
        runCurrent()
        assertEquals(listOf(10.minutes), connector.starts)
    }

    @Test
    fun `a wait that started offline ends when the device gets back online`() = runTest {
        val connectivity = TestConnectivityService()
        val connector = TestHubConnector(testScheduler) {
            if (index == 0) {
                connectivity.online.value = false
                throw HubConnectionHttpException(HttpStatusCode.Forbidden, "Forbidden")
            }
            connected()
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            connectivity = connectivity,
        ).launchIn(this)
        advanceTimeBy(30.seconds)
        runCurrent()
        assertEquals(1, connector.sessions.size)

        connectivity.online.value = true
        runCurrent()
        assertEquals(listOf(Duration.ZERO, 30.seconds), connector.starts)
    }

    @Test
    fun `connectivity checks that throw count as online`() = runTest {
        val connectivity = TestConnectivityService(
            availableFlowThrows = true,
            isInternetAvailableThrows = true,
        )
        assertTransientCadence(connectivity)
    }

    @Test
    fun `a connectivity flow that throws while offline leaves the wait to the timeout`() = runTest {
        val connectivity = TestConnectivityService(
            online = false,
            availableFlowThrows = true,
        )
        assertTransientCadence(connectivity)
    }

    @Test
    fun `attempt starts are never less than a second apart`() = runTest {
        val outcomes: List<suspend TestHubSession.() -> Unit> = listOf(
            { throw IOException("Connection reset") },
            { connected() },
            { throw HubConnectionHttpException(HttpStatusCode.Unauthorized, "Unauthorized") },
            { throw HubConnectionHttpException(HttpStatusCode.Forbidden, "Forbidden") },
            { throw CancellationException("Engine closed") },
        )
        val connector = TestHubConnector(testScheduler) {
            outcomes[index % outcomes.size].invoke(this)
        }

        // The policy asks for a much shorter delay
        // than the floor every time.
        val job = createSupervisor(
            connector = connector,
            policy = NotificationsHubPolicy(
                transientBaseDelay = 1.milliseconds,
                transientMaxDelay = 10.milliseconds,
                rejectedBaseDelay = 1.milliseconds,
                rejectedMaxDelay = 10.milliseconds,
                provideRandomDouble = { 0.5 },
            ),
        ).launchIn(this)
        advanceTimeBy(1.hours)
        runCurrent()

        val gaps = connector.starts.gaps()
        assertTrue(gaps.size >= 3_000, "Only ${gaps.size} attempts")
        assertTrue(gaps.all { it >= 1.seconds }, "Gaps: ${gaps.filter { it < 1.seconds }}")
        assertTrue(job.isActive)
    }

    @Test
    fun `account changes that wake rejected waits keep attempts a second apart`() = runTest {
        val account = MutableStateFlow<BitwardenToken?>(createBitwardenToken())
        val connector = TestHubConnector(testScheduler) {
            throw HubConnectionHttpException(HttpStatusCode.Forbidden, "Forbidden")
        }

        val job = createSupervisor(
            connector = connector,
            account = account,
        ).launchIn(this)
        backgroundScope.launch {
            var version = 0
            while (true) {
                delay(100.milliseconds)
                account.value = createBitwardenToken(accessToken = "token-${version++}")
            }
        }
        advanceTimeBy(10.minutes)
        runCurrent()

        val gaps = connector.starts.gaps()
        assertTrue(gaps.size >= 500, "Only ${gaps.size} attempts")
        assertTrue(gaps.all { it >= 1.seconds }, "Gaps: ${gaps.filter { it < 1.seconds }}")
        assertTrue(job.isActive)
    }

    @Test
    fun `a cancellation thrown by the connector is retried`() = runTest {
        val connector = TestHubConnector(testScheduler) {
            if (index == 0) {
                throw CancellationException("Engine closed")
            }
            connected()
            awaitCancellation()
        }

        val job = createSupervisor(
            connector = connector,
        ).launchIn(this)
        advanceTimeBy(10.seconds)
        runCurrent()

        assertEquals(listOf(Duration.ZERO, 1.seconds), connector.starts)
        assertTrue(job.isActive)

        job.cancel()
        runCurrent()
        assertTrue(connector.sessions[1].closed)
        assertTrue(job.isCancelled)
    }

    @Test
    fun `messages reach the callback`() = runTest {
        val messages = mutableListOf<Any>()
        val connector = TestHubConnector(testScheduler) {
            connected()
            message("first")
            message("second")
            awaitCancellation()
        }

        createSupervisor(
            connector = connector,
            onMessage = { messages += it },
        ).launchIn(this)
        runCurrent()

        assertEquals(listOf<Any>("first", "second"), messages)
    }

    @Test
    fun `a failed attempt goes from connecting to waiting`() = runTest {
        val forbidden = HubConnectionHttpException(HttpStatusCode.Forbidden, "Forbidden")
        val connector = TestHubConnector(testScheduler) {
            if (index == 0) {
                throw forbidden
            }
            connected()
            awaitCancellation()
        }
        val supervisor = createSupervisor(
            connector = connector,
        )
        assertEquals(NotificationsHubStatus.Connecting, supervisor.status.value)

        val statuses = recordStatuses(supervisor)
        supervisor.launchIn(this)
        runCurrent()
        val waiting = NotificationsHubStatus.Waiting(
            delay = 5.minutes,
            failure = NotificationsHubFailure.Rejected(
                code = HttpStatusCode.Forbidden.value,
                cause = forbidden,
            ),
        )
        assertEquals(
            listOf(NotificationsHubStatus.Connecting, waiting),
            statuses,
        )

        advanceTimeBy(5.minutes)
        runCurrent()
        assertEquals(
            listOf(
                NotificationsHubStatus.Connecting,
                waiting,
                NotificationsHubStatus.Connecting,
                NotificationsHubStatus.Connected,
            ),
            statuses,
        )
    }

    @Test
    fun `a session that ends goes from connected to waiting`() = runTest {
        val reset = IOException("Connection reset")
        val connector = TestHubConnector(testScheduler) {
            connected()
            delay(2.seconds)
            if (index == 0) {
                throw reset
            }
            // A clean close.
        }
        val supervisor = createSupervisor(
            connector = connector,
        )

        val statuses = recordStatuses(supervisor)
        supervisor.launchIn(this)
        runCurrent()
        assertEquals(
            listOf(NotificationsHubStatus.Connecting, NotificationsHubStatus.Connected),
            statuses,
        )

        advanceTimeBy(2.seconds + 1.seconds + 2.seconds)
        runCurrent()
        assertEquals(
            listOf(
                NotificationsHubStatus.Connecting,
                NotificationsHubStatus.Connected,
                NotificationsHubStatus.Waiting(
                    delay = 1.seconds,
                    failure = NotificationsHubFailure.Transient(
                        code = BitwardenService.Error.CODE_UNKNOWN,
                        cause = reset,
                    ),
                ),
                NotificationsHubStatus.Connecting,
                NotificationsHubStatus.Connected,
                NotificationsHubStatus.Waiting(
                    delay = 2.seconds,
                    failure = NotificationsHubFailure.Transient(
                        code = BitwardenService.Error.CODE_UNKNOWN,
                        cause = null,
                    ),
                ),
            ),
            statuses,
        )
    }

    /**
     * Runs a supervisor whose attempts fail without network and
     * asserts that it keeps retrying at the transient cadence.
     */
    private fun TestScope.assertTransientCadence(
        connectivity: ConnectivityService,
    ) {
        val connector = TestHubConnector(testScheduler) {
            throw IOException("Network is unreachable")
        }

        val job = createSupervisor(
            connector = connector,
            connectivity = connectivity,
        ).launchIn(this)
        advanceTimeBy(1.minutes)
        runCurrent()

        val expectedGaps = listOf(1, 2, 4, 8, 16).map { it.seconds }
        assertEquals(expectedGaps, connector.starts.gaps())
        assertTrue(job.isActive)
    }

    /**
     * Records every status of the [supervisor]: the collector runs
     * eagerly, so no status is conflated away.
     */
    private fun TestScope.recordStatuses(
        supervisor: NotificationsHubSupervisor,
    ): List<NotificationsHubStatus> {
        val statuses = mutableListOf<NotificationsHubStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            supervisor.status.toList(statuses)
        }
        return statuses
    }

    /** Runs the supervisor until the test ends. */
    private fun NotificationsHubSupervisor.launchIn(scope: TestScope): Job =
        scope.backgroundScope.launch { run() }

    private fun TestScope.createSupervisor(
        connector: NotificationsHubConnector,
        account: Flow<BitwardenToken?> = MutableStateFlow(createBitwardenToken()),
        connectivity: ConnectivityService = TestConnectivityService(),
        tokenProvider: NotificationsHubTokenProvider = NotificationsHubTokenProvider { user, _ -> user },
        policy: NotificationsHubPolicy = testPolicy(),
        onReconnected: () -> Unit = {},
        onMessage: (Any) -> Unit = {},
    ) = NotificationsHubSupervisor(
        account = account,
        connectivity = connectivity,
        tokenProvider = tokenProvider,
        connector = connector,
        policy = policy,
        onReconnected = onReconnected,
        onMessage = onMessage,
        timeSource = testScheduler.timeSource,
    )
}
