package com.artemchep.keyguard.feature.authrequest

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.authrequest.AuthRequestEvents
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The servers do not report a request denied on another device,
 * so the screens load the requests again at this interval, as the
 * Bitwarden apps do.
 */
private val SAFETY_RELOAD_INTERVAL = 5.minutes

/**
 * Emits each time the requests of the [accountIds] should be loaded
 * from the server: at once, on each change reported by the
 * [authRequestEvents], on each of the [manualReloads] and every
 * [SAFETY_RELOAD_INTERVAL].
 */
internal fun authRequestReloads(
    accountIds: Set<AccountId>,
    authRequestEvents: AuthRequestEvents,
    manualReloads: Flow<Unit>,
): Flow<Unit> = merge(
    authRequestEvents.changes
        .filter { accountId -> accountId in accountIds }
        .map { },
    manualReloads,
    safetyReloads(),
).onStart { emit(Unit) }

private fun safetyReloads(): Flow<Unit> = flow {
    while (true) {
        delay(SAFETY_RELOAD_INTERVAL)
        emit(Unit)
    }
}

/** The reloads asked by the user, see [AuthRequestState.onReload]. */
internal class AuthRequestManualReloads {
    private val reloadsSink = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val reloadingSink = MutableStateFlow(false)

    val reloads: Flow<Unit> = reloadsSink.asSharedFlow()

    fun reload() {
        reloadingSink.value = true
        reloadsSink.tryEmit(Unit)
    }

    /** Ends the reload, once the requests are loaded. */
    fun onLoaded() {
        reloadingSink.value = false
    }

    fun toState(
        items: Flow<ImmutableList<AuthRequestItem>>,
    ): Flow<AuthRequestState> = combine(items, reloadingSink) { list, reloading ->
        AuthRequestState(
            items = Loadable.Ok(list),
            reloading = reloading,
            onReload = ::reload,
        )
    }
}

/**
 * Renders at once and again at each of the [expirations], so the
 * screens drop an expired request without asking the server.
 */
internal fun <T> renderUntilExpired(
    expirations: List<Instant>,
    render: suspend (now: Instant) -> T,
): Flow<T> = flow {
    val start = Clock.System.now()
    emit(render(start))
    expirations
        .filter { expiration -> expiration > start }
        .distinct()
        .sorted()
        .forEach { expiration ->
            delay(expiration - Clock.System.now())
            emit(render(Clock.System.now()))
        }
}
