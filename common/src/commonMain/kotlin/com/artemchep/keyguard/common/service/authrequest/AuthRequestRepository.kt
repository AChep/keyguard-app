package com.artemchep.keyguard.common.service.authrequest

import arrow.core.Either
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * The single source of the access requests that wait for an answer,
 * see [DAuthRequest]. The use cases and the server notifications go
 * through it.
 */
interface AuthRequestRepository {
    /**
     * The pending requests of each account as last loaded from its
     * server, or why the last load failed. An account is missing
     * until its requests are loaded once.
     */
    val state: StateFlow<Map<AccountId, Either<Throwable, List<DAuthRequest>>>>

    /**
     * Emits the [state] of the account, and keeps it fresh while
     * collected: loads the requests at once and again every few
     * minutes, as not every server reports the answers given on
     * other devices.
     */
    fun observe(
        accountId: AccountId,
    ): Flow<Either<Throwable, List<DAuthRequest>>>

    /**
     * Loads the pending requests of the account from its server,
     * updates the [state] and returns them.
     */
    suspend fun refresh(
        accountId: AccountId,
    ): List<DAuthRequest>
}
