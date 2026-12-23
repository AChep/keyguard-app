package com.artemchep.keyguard.provider.bitwarden.usecase.util

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.util.ReconnectBackoff
import com.artemchep.keyguard.common.util.RetryPolicy
import com.artemchep.keyguard.common.util.retryWithPolicy
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.provider.bitwarden.api.refresh
import com.artemchep.keyguard.common.util.getHttpCode
import io.ktor.client.HttpClient
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.Json

private val mutex = Mutex()

private val mutexPerUserId = mutableMapOf<String, Mutex>()

/**
 * Runs the [block] with the access token of the [user], refreshing
 * the token when needed:
 * - an expired token is refreshed before each call of the [block];
 * - a 401 from the [block] refreshes the token and retries the
 *   [block] once, after a short delay. A second 401 fails the call
 *   with that exception, so a server that answers 401 to every
 *   request does not cause an endless refresh loop.
 *
 * Other exceptions are rethrown at once.
 */
internal suspend fun <T> withRefreshableAccessToken(
    base64Service: Base64Service,
    httpClient: HttpClient,
    json: Json,
    db: VaultDatabaseManager,
    user: BitwardenToken,
    block: suspend (BitwardenToken) -> T,
): T = withRefreshableAccessToken(
    user = user,
    clock = Clock.System,
    refresh = {
        getAndUpdateUserTokenWithLock(
            base64Service = base64Service,
            httpClient = httpClient,
            json = json,
            db = db,
            user = it,
        )
    },
    block = block,
)

/**
 * [withRefreshableAccessToken] with the [clock] and the [refresh]
 * passed in.
 */
internal suspend fun <T> withRefreshableAccessToken(
    user: BitwardenToken,
    clock: Clock,
    refresh: suspend (BitwardenToken) -> BitwardenToken,
    block: suspend (BitwardenToken) -> T,
): T {
    // Refresh the token immediately if the expiration date has
    // already passed. A failed refresh propagates at once. The
    // retry below always runs with a just-refreshed token.
    val token = user.token
    var latestToken = if (token != null && clock.now() > token.expirationDate) {
        refresh(user)
    } else {
        user
    }
    val policy = RetryPolicy(
        maxAttempts = 2,
        delayBeforeRetry = { ReconnectBackoff().nextDelayMs().milliseconds },
        shouldRetry = { e ->
            e.getHttpCode() == HttpStatusCode.Unauthorized.value
        },
    )
    return retryWithPolicy(
        policy = policy,
        onRetry = {
            latestToken = refresh(latestToken)
        },
    ) {
        block(latestToken)
    }
}

/**
 * Calls [getAndUpdateUserToken] while holding the lock of the [user]'s
 * account, so the refreshes of one account run one at a time. A caller
 * that waited for another refresh gets the account row that refresh
 * wrote, without a network call.
 */
internal suspend fun getAndUpdateUserTokenWithLock(
    base64Service: Base64Service,
    httpClient: HttpClient,
    json: Json,
    db: VaultDatabaseManager,
    user: BitwardenToken,
): BitwardenToken {
    val m = mutex.withLock {
        // Get or create a mutex specific to this
        // account. We never delete it because we do
        // not expect a user creating & deleting dozens
        // of accounts.
        mutexPerUserId.getOrPut(user.id) { Mutex() }
    }
    return m.withLock {
        getAndUpdateUserToken(
            base64Service = base64Service,
            httpClient = httpClient,
            json = json,
            db = db,
            user = user,
        )
    }
}

suspend fun getAndUpdateUserToken(
    base64Service: Base64Service,
    httpClient: HttpClient,
    json: Json,
    db: VaultDatabaseManager,
    user: BitwardenToken,
): BitwardenToken {
    if (user.token == null) {
        throw IllegalStateException("Help")
    }

    val newUser = db.mutate("RefreshToken") {
        it.accountQueries
            .getByAccountId(user.id)
            .executeAsOneOrNull()
    }.bind()
    val newUserToken = newUser?.data_ as? BitwardenToken
        ?: error("Account no longer exists")
    if (newUserToken != user) {
        return newUserToken
    }

    // TODO: This one may also crash the server!
    val login = refresh(
        base64Service = base64Service,
        httpClient = httpClient,
        json = json,
        env = user.env.back(),
        token = user.token,
    )
    val token = BitwardenToken.Token(
        refreshToken = login.refreshToken,
        accessToken = login.accessToken,
        expirationDate = login.accessTokenExpiryDate,
    )
    return db.mutate("RefreshToken") { database ->
        val current = database.accountQueries.getByAccountId(user.id)
            .executeAsOneOrNull()?.data_ as? BitwardenToken
            ?: error("Account no longer exists")
        // A concurrent re-login owns its newer credentials. Certificate changes
        // are independent and must survive this refresh.
        val sameLogin = current.loginGeneration == user.loginGeneration &&
                current.key == user.key && current.sso == user.sso
        if (!sameLogin || current.token != user.token) {
            current
        } else {
            current.copy(token = token).also { updated ->
                database.accountQueries.insert(accountId = updated.id, data = updated)
            }
        }
    }.bind()
}
