package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.usecase.GetAuthRequests
import com.artemchep.keyguard.common.usecase.RefreshAuthRequests
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.auth_request_unknown_device
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
fun produceAuthRequestsScreenState(
    accountId: AccountId,
) = with(currentKoinScope()) {
    produceAuthRequestsScreenState(
        accountId = accountId,
        getAuthRequests = get(),
        refreshAuthRequests = get(),
    )
}

@Composable
fun produceAuthRequestsScreenState(
    accountId: AccountId,
    getAuthRequests: GetAuthRequests,
    refreshAuthRequests: RefreshAuthRequests,
): AuthRequestState = produceScreenState(
    key = "auth_requests",
    initial = AuthRequestState(),
    args = arrayOf(
        accountId,
        getAuthRequests,
        refreshAuthRequests,
    ),
) {
    authRequestsScreenStateProducer(
        accountId = accountId,
        getAuthRequests = getAuthRequests,
        refreshAuthRequests = refreshAuthRequests,
    )
}

/** Lists the pending requests of an account. */
suspend fun RememberStateFlowScope.authRequestsScreenStateProducer(
    accountId: AccountId,
    getAuthRequests: GetAuthRequests,
    refreshAuthRequests: RefreshAuthRequests,
): Flow<AuthRequestState> {
    val unknownDevice = translate(Res.string.auth_request_unknown_device)

    val manualReloads = AuthRequestManualReloads(this, refreshAuthRequests(accountId))

    fun createRequestItem(
        request: DAuthRequest,
    ) = AuthRequestItem.Request(
        id = "request.${request.id}",
        deviceKind = authRequestDeviceKind(request.deviceType),
        device = request.deviceType ?: unknownDevice,
        fingerprint = request.fingerprint,
        ipAddress = request.ipAddress,
        creationDate = request.creationDate,
        onClick = {
            val route = AuthRequestRoute(
                accountId = request.accountId,
                requestId = request.id,
            )
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )

    val itemsFlow = getAuthRequests(accountId)
        .dropExpired()
        .map { result ->
            result
                .fold(
                    ifLeft = { e ->
                        listOf(authRequestErrorItem(e, id = "error"))
                    },
                    ifRight = { requests ->
                        requests.map(::createRequestItem)
                    },
                )
                .transformShapes()
                .toImmutableList()
        }
    return manualReloads.toState(itemsFlow)
}
