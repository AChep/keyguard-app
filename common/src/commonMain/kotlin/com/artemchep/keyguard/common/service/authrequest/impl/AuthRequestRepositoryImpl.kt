package com.artemchep.keyguard.common.service.authrequest.impl

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.model.filterPending
import com.artemchep.keyguard.common.service.authrequest.AuthRequestRemoteDataSource
import com.artemchep.keyguard.common.service.authrequest.AuthRequestRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/**
 * The official server reports neither a denial nor an approval
 * given on another device, so the watched requests load again at
 * this interval, as the Bitwarden apps do.
 */
private val REFRESH_INTERVAL = 5.minutes

class AuthRequestRepositoryImpl(
    private val remoteDataSource: AuthRequestRemoteDataSource,
) : AuthRequestRepository {
    private val stateSink =
        MutableStateFlow<Map<AccountId, Either<Throwable, List<DAuthRequest>>>>(emptyMap())

    override val state = stateSink.asStateFlow()

    private val loadMutexesMutex = Mutex()

    /**
     * Runs one load of each account at a time, so an older
     * load can not overwrite the result of a newer one.
     */
    private val loadMutexes = mutableMapOf<AccountId, Mutex>()

    override fun observe(
        accountId: AccountId,
    ): Flow<Either<Throwable, List<DAuthRequest>>> = channelFlow {
        launch {
            while (true) {
                // A failed load shows up in the state.
                runCatchingNonFatal {
                    refresh(accountId)
                }
                delay(REFRESH_INTERVAL)
            }
        }
        stateSink
            .mapNotNull { state -> state[accountId] }
            .distinctUntilChanged()
            .collect { result ->
                send(result)
            }
    }

    override suspend fun refresh(
        accountId: AccountId,
    ): List<DAuthRequest> = loadMutex(accountId).withLock {
        val result = runCatchingNonFatal {
            remoteDataSource.list(accountId)
                .filterPending(now = Clock.System.now())
        }
        val entry = result.fold(
            onSuccess = { requests -> requests.right() },
            onFailure = { e -> e.left() },
        )
        stateSink.update { state ->
            state + (accountId to entry)
        }
        result.getOrThrow()
    }

    private suspend fun loadMutex(
        accountId: AccountId,
    ): Mutex = loadMutexesMutex.withLock {
        loadMutexes.getOrPut(accountId) { Mutex() }
    }
}
