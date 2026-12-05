package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.service.connectivity.ConnectivityService
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** A policy without jitter: a random of 0.5 gives a jitter multiplier of exactly 1.0. */
internal fun testPolicy() = NotificationsHubPolicy(
    provideRandomDouble = { 0.5 },
)

internal fun BitwardenToken.withAccessToken(
    accessToken: String,
) = copy(
    token = requireNotNull(token).copy(
        accessToken = accessToken,
    ),
)

/**
 * Connectivity that a test turns on and off with [online]. The flow and
 * the check can throw instead, as they do on some Android devices.
 */
internal class TestConnectivityService(
    online: Boolean = true,
    private val availableFlowThrows: Boolean = false,
    private val isInternetAvailableThrows: Boolean = false,
) : ConnectivityService {
    val online = MutableStateFlow(online)

    override val availableFlow: Flow<Unit> = this.online
        .onStart { check(!availableFlowThrows) { "Too many network callbacks" } }
        .filter { it }
        .map { }

    override fun isInternetAvailable(): Boolean {
        check(!isInternetAvailableThrows) { "No network capabilities" }
        return online.value
    }
}

/**
 * Records every connection and runs the [behavior] of the test
 * as the connection.
 */
internal class TestHubConnector(
    private val scheduler: TestCoroutineScheduler,
    private val behavior: suspend TestHubSession.() -> Unit,
) : NotificationsHubConnector {
    val sessions = mutableListOf<TestHubSession>()

    /** The virtual time each connection started at. */
    val starts: List<Duration>
        get() = sessions.map { it.startedAt }

    override suspend fun connect(
        user: BitwardenToken,
        onConnected: () -> Unit,
        onMessage: (Any) -> Unit,
    ) {
        val session = TestHubSession(
            index = sessions.size,
            user = user,
            startedAt = scheduler.currentTime.milliseconds,
            onConnected = onConnected,
            onMessage = onMessage,
        )
        sessions += session
        try {
            session.behavior()
        } finally {
            session.closed = true
        }
    }
}

internal class TestHubSession(
    val index: Int,
    val user: BitwardenToken,
    val startedAt: Duration,
    private val onConnected: () -> Unit,
    private val onMessage: (Any) -> Unit,
) {
    var closed = false

    fun connected() = onConnected()

    fun message(message: Any) = onMessage(message)
}

internal fun List<Duration>.gaps(): List<Duration> = zipWithNext { a, b -> b - a }
