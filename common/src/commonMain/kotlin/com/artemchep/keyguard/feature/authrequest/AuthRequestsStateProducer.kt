package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Composable
import arrow.core.Either
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.service.authrequest.AuthRequestEvents
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAuthRequests
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.auth_request_unknown_device
import com.artemchep.keyguard.res.fingerprint_phrase
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import org.koin.compose.currentKoinScope
import kotlin.time.Instant

@Composable
fun produceAuthRequestsScreenState() = with(currentKoinScope()) {
    produceAuthRequestsScreenState(
        getAccounts = get(),
        getAuthRequests = get(),
        authRequestEvents = get(),
        dateFormatter = get(),
    )
}

@Composable
fun produceAuthRequestsScreenState(
    getAccounts: GetAccounts,
    getAuthRequests: GetAuthRequests,
    authRequestEvents: AuthRequestEvents,
    dateFormatter: DateFormatter,
): AuthRequestState = produceScreenState(
    key = "auth_requests",
    initial = AuthRequestState(),
    args = arrayOf(
        getAccounts,
        getAuthRequests,
        authRequestEvents,
        dateFormatter,
    ),
) {
    authRequestsScreenStateProducer(
        getAccounts = getAccounts,
        getAuthRequests = getAuthRequests,
        authRequestEvents = authRequestEvents,
        dateFormatter = dateFormatter,
    )
}

/** The pending requests of an account, or why they could not be loaded. */
private class AccountAuthRequests(
    val account: DAccount,
    val requests: Either<Throwable, List<DAuthRequest>>,
)

/**
 * Lists the pending requests of all the Bitwarden accounts, each
 * account with requests under a title of its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun RememberStateFlowScope.authRequestsScreenStateProducer(
    getAccounts: GetAccounts,
    getAuthRequests: GetAuthRequests,
    authRequestEvents: AuthRequestEvents,
    dateFormatter: DateFormatter,
): Flow<AuthRequestState> {
    val fingerprintTitle = translate(Res.string.fingerprint_phrase)
    val unknownDevice = translate(Res.string.auth_request_unknown_device)
    val manualReloads = AuthRequestManualReloads()

    fun createRequestItem(
        request: DAuthRequest,
    ) = AuthRequestItem.Request(
        id = request.id,
        fingerprintTitle = fingerprintTitle,
        fingerprint = request.fingerprint,
        deviceType = request.deviceType ?: unknownDevice,
        date = dateFormatter.formatDateTime(request.creationDate),
        onClick = {
            val route = AuthRequestRoute(
                accountId = request.accountId,
                requestId = request.id,
            )
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )

    suspend fun createAccountItems(
        accountRequests: AccountAuthRequests,
        now: Instant,
    ): List<AuthRequestItem> {
        val account = accountRequests.account
        val items = accountRequests.requests.fold(
            ifLeft = { e ->
                listOf(authRequestErrorItem(e, id = "error.${account.id.id}"))
            },
            ifRight = { requests ->
                requests
                    .filter { request -> !request.isExpired(now) }
                    .map(::createRequestItem)
            },
        )
        if (items.isEmpty()) {
            return emptyList()
        }

        val accountItem = AuthRequestItem.Account(
            id = "account.${account.id.id}",
            email = account.username.orEmpty(),
            server = account.host,
        )
        return listOf(accountItem) + items
    }

    suspend fun loadAccountRequests(
        accounts: List<DAccount>,
    ): List<AccountAuthRequests> = coroutineScope {
        accounts
            .map { account ->
                async {
                    val requests = getAuthRequests(account.id)
                        .attempt()
                        .bind()
                    AccountAuthRequests(account, requests)
                }
            }
            .awaitAll()
    }

    val itemsFlow = getAccounts()
        .map { accounts ->
            accounts
                .filter { account -> account.type == AccountType.BITWARDEN }
                .sorted()
        }
        .distinctUntilChanged()
        .flatMapLatest { accounts ->
            authRequestReloads(
                accountIds = accounts.map { account -> account.id }.toSet(),
                authRequestEvents = authRequestEvents,
                manualReloads = manualReloads.reloads,
            ).transformLatest {
                val accountRequests = loadAccountRequests(accounts)
                manualReloads.onLoaded()

                val expirations = accountRequests
                    .flatMap { it.requests.getOrNull().orEmpty() }
                    .map { request -> request.expirationDate }
                val itemsUntilExpired = renderUntilExpired(expirations) { now ->
                    accountRequests
                        .flatMap { createAccountItems(it, now) }
                        .transformShapes()
                        .toImmutableList()
                }
                emitAll(itemsUntilExpired)
            }
        }
    return manualReloads.toState(itemsFlow)
}
