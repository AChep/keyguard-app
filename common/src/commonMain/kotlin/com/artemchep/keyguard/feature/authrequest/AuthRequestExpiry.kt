package com.artemchep.keyguard.feature.authrequest

import arrow.core.Either
import com.artemchep.keyguard.common.model.DAuthRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Renders at once and again at each of the [expirations], so the
 * screens drop an expired request without asking the server.
 */
internal fun <T> renderUntilExpired(
    expirations: List<Instant>,
    clock: Clock = Clock.System,
    render: suspend (now: Instant) -> T,
): Flow<T> = flow {
    val start = clock.now()
    emit(render(start))
    expirations
        .filter { expiration -> expiration > start }
        .distinct()
        .sorted()
        .forEach { expiration ->
            delay(expiration - clock.now())
            emit(render(clock.now()))
        }
}

/** Emits each result, and again without a request once it expires. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Either<Throwable, List<DAuthRequest>>>.dropExpired(
    clock: Clock = Clock.System,
): Flow<Either<Throwable, List<DAuthRequest>>> = transformLatest { result ->
    val expirations = result.getOrNull().orEmpty()
        .map { request -> request.expirationDate }
    val resultUntilExpired = renderUntilExpired(expirations, clock) { now ->
        result.map { requests ->
            requests.filter { request -> !request.isExpired(now) }
        }
    }
    emitAll(resultUntilExpired)
}
