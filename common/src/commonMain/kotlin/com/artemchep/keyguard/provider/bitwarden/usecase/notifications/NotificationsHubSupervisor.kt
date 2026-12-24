package com.artemchep.keyguard.provider.bitwarden.usecase.notifications

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.connectivity.ConnectivityService
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The minimum time between the starts of two connection attempts. */
private val MIN_ATTEMPT_INTERVAL = 1.seconds

/**
 * What an attempt fails with when the connector returns without an
 * exception: the session closed cleanly, or the connection closed
 * before it was established.
 */
private val CLOSED_WITHOUT_FAILURE = NotificationsHubFailure.Transient(
    code = BitwardenService.Error.CODE_UNKNOWN,
    cause = null,
)

/**
 * Keeps one account connected to the notifications hub until cancelled.
 *
 * Every attempt waits for connectivity and for the [account] to have a
 * token, starts at least [MIN_ATTEMPT_INTERVAL] after the previous one, gets
 * the account to connect with from [tokenProvider] and connects with
 * [connector]. After each attempt the [policy] decides how long to wait;
 * received messages never shorten that. The [status] follows the loop.
 *
 * Not thread-safe, call [run] once per instance.
 *
 * @param account the latest row of the account, `null` if there is none
 * @param onReconnected called on every connection except one made by the
 * very first attempt, for a catch-up sync: changes made while earlier
 * attempts failed or after a session ended would be missed otherwise
 * @param onMessage called with every message the hub sends
 */
internal class NotificationsHubSupervisor(
    private val account: Flow<BitwardenToken?>,
    private val connectivity: ConnectivityService,
    private val tokenProvider: NotificationsHubTokenProvider,
    private val connector: NotificationsHubConnector,
    private val policy: NotificationsHubPolicy,
    private val onReconnected: () -> Unit,
    private val onMessage: (Any) -> Unit,
    private val timeSource: TimeSource.WithComparableMarks,
) {
    /** The outcome of an attempt and the account rows it used. */
    private class Round(
        val attempt: NotificationsHubAttempt,
        val users: List<BitwardenToken>,
    )

    /**
     * `true` once the first attempt of this supervisor has finished,
     * whatever its outcome. Every later connection catches up.
     */
    private var firstAttemptFinished = false

    private val _status = MutableStateFlow<NotificationsHubStatus>(NotificationsHubStatus.Connecting)

    /**
     * What the loop is doing. A collector may miss a status that is
     * replaced before the collector gets to run.
     */
    val status: StateFlow<NotificationsHubStatus> = _status.asStateFlow()

    suspend fun run(): Nothing = coroutineScope {
        val accountState = account.stateIn(this)
        loop(accountState)
    }

    private suspend fun loop(
        accountState: StateFlow<BitwardenToken?>,
    ): Nothing {
        var previousAttemptStart: ComparableTimeMark? = null
        var refreshToken = false
        while (true) {
            if (previousAttemptStart != null) {
                val elapsed = previousAttemptStart.elapsedNow()
                if (elapsed < MIN_ATTEMPT_INTERVAL) {
                    delay(MIN_ATTEMPT_INTERVAL - elapsed)
                }
            }
            // We must have internet access to connect to the
            // notifications service. The check may throw on some
            // devices: then try anyway, an attempt without network
            // fails on its own and the policy backs off.
            runCatchingUnlessCancelled {
                connectivity.awaitAvailable()
            }
            val user = accountState
                .filterNotNull()
                .first { it.token != null }

            previousAttemptStart = timeSource.markNow()
            _status.value = NotificationsHubStatus.Connecting
            val round = attempt(
                user = user,
                force = refreshToken,
            )
            firstAttemptFinished = true
            val decision = policy.next(round.attempt)
            refreshToken = decision.refreshToken
            _status.value = NotificationsHubStatus.Waiting(
                delay = decision.delay,
                failure = round.attempt.failure,
            )
            await(
                decision = decision,
                accountState = accountState,
                attemptUsers = round.users,
            )
        }
    }

    // Every failure is classified and retried, so the loop ends only
    // on cancellation. A cancellation that comes from elsewhere, for
    // example from a closed HTTP engine, is a failure to retry.
    private suspend fun attempt(
        user: BitwardenToken,
        force: Boolean,
    ): Round {
        val connectUser = runCatchingUnlessCancelled {
            tokenProvider.get(
                user = user,
                force = force,
            )
        }.getOrElse { e ->
            val failure = classifyNotificationsHubFailure(e)
            return Round(
                attempt = NotificationsHubAttempt.RefreshFailed(failure),
                users = listOf(user),
            )
        }

        var connectedAt: ComparableTimeMark? = null
        val failure = runCatchingUnlessCancelled {
            connector.connect(
                user = connectUser,
                onConnected = {
                    connectedAt = timeSource.markNow()
                    _status.value = NotificationsHubStatus.Connected
                    // After a reconnect we do not know what has
                    // changed in-between, so catch up.
                    if (firstAttemptFinished) {
                        onReconnected()
                    }
                },
                onMessage = onMessage,
            )
        }.fold(
            onSuccess = { CLOSED_WITHOUT_FAILURE },
            onFailure = ::classifyNotificationsHubFailure,
        )

        val connectedFor = connectedAt?.elapsedNow()
        val attempt = if (connectedFor != null) {
            NotificationsHubAttempt.Ended(
                connectedFor = connectedFor,
                failure = failure,
            )
        } else {
            NotificationsHubAttempt.Failed(
                failure = failure,
            )
        }
        return Round(
            attempt = attempt,
            users = listOf(user, connectUser),
        )
    }

    /**
     * Waits for the [decision]'s delay. The wait ends early when the
     * decision allows it and the account changes to a row the attempt
     * did not use, or when the device was offline at the start of the
     * wait and gets back online.
     */
    private suspend fun await(
        decision: NotificationsHubDecision,
        accountState: StateFlow<BitwardenToken?>,
        attemptUsers: List<BitwardenToken>,
    ) {
        val wakeUps = buildList {
            if (decision.wakeOnAccountChange) {
                // The account flow may still hold the row from before
                // a token refresh of the attempt, ignore it.
                val accountChanged = accountState
                    .filter { it == null || it !in attemptUsers }
                    .map { }
                add(accountChanged)
            }
            if (!isOnline()) {
                // A failing connectivity flow ends without a
                // wake up, the timeout still ends the wait.
                val backOnline = connectivity.availableFlow
                    .filter { isOnline() }
                    .catch { }
                add(backOnline)
            }
        }
        withTimeoutOrNull(decision.delay) {
            // The flows may complete without a wake up,
            // then only the timeout ends the wait.
            merge(*wakeUps.toTypedArray()).firstOrNull()
                ?: awaitCancellation()
        }
    }

    /**
     * [ConnectivityService.isInternetAvailable], but a check that throws,
     * as it does on some devices, counts as online, see [loop].
     */
    private suspend fun isOnline(): Boolean = runCatchingUnlessCancelled {
        connectivity.isInternetAvailable()
    }.getOrDefault(true)
}
