package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.authrequest.AuthRequestEvents
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAuthRequestById
import com.artemchep.keyguard.common.usecase.RespondToAuthRequest
import com.artemchep.keyguard.common.util.getHttpCode
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.auth_request_answered_note
import com.artemchep.keyguard.res.auth_request_confirm
import com.artemchep.keyguard.res.auth_request_confirmed
import com.artemchep.keyguard.res.auth_request_denied
import com.artemchep.keyguard.res.auth_request_deny
import com.artemchep.keyguard.res.auth_request_device_type
import com.artemchep.keyguard.res.auth_request_expiration
import com.artemchep.keyguard.res.auth_request_expired_note
import com.artemchep.keyguard.res.auth_request_header_text
import com.artemchep.keyguard.res.auth_request_header_title
import com.artemchep.keyguard.res.auth_request_ip_address
import com.artemchep.keyguard.res.auth_request_not_found_note
import com.artemchep.keyguard.res.auth_request_time
import com.artemchep.keyguard.res.auth_request_unknown_device
import com.artemchep.keyguard.res.fingerprint_phrase
import io.ktor.http.HttpStatusCode
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope
import kotlin.time.Instant

@Composable
fun produceAuthRequestScreenState(
    accountId: AccountId,
    requestId: String,
) = with(currentKoinScope()) {
    produceAuthRequestScreenState(
        accountId = accountId,
        requestId = requestId,
        getAccounts = get(),
        getAuthRequestById = get(),
        respondToAuthRequest = get(),
        authRequestEvents = get(),
        dateFormatter = get(),
    )
}

@Composable
fun produceAuthRequestScreenState(
    accountId: AccountId,
    requestId: String,
    getAccounts: GetAccounts,
    getAuthRequestById: GetAuthRequestById,
    respondToAuthRequest: RespondToAuthRequest,
    authRequestEvents: AuthRequestEvents,
    dateFormatter: DateFormatter,
): AuthRequestState = produceScreenState(
    key = "auth_request",
    initial = AuthRequestState(),
    args = arrayOf(
        accountId,
        requestId,
        getAccounts,
        getAuthRequestById,
        respondToAuthRequest,
        authRequestEvents,
        dateFormatter,
    ),
) {
    authRequestScreenStateProducer(
        accountId = accountId,
        requestId = requestId,
        getAccounts = getAccounts,
        getAuthRequestById = getAuthRequestById,
        respondToAuthRequest = respondToAuthRequest,
        authRequestEvents = authRequestEvents,
        dateFormatter = dateFormatter,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
suspend fun RememberStateFlowScope.authRequestScreenStateProducer(
    accountId: AccountId,
    requestId: String,
    getAccounts: GetAccounts,
    getAuthRequestById: GetAuthRequestById,
    respondToAuthRequest: RespondToAuthRequest,
    authRequestEvents: AuthRequestEvents,
    dateFormatter: DateFormatter,
): Flow<AuthRequestState> {
    val executor = screenExecutor()
    val manualReloads = AuthRequestManualReloads()

    fun respond(
        approve: Boolean,
        successText: StringResource,
    ) {
        val io = respondToAuthRequest(accountId, requestId, approve)
            .effectMap {
                val message = ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = translate(successText),
                )
                message(message)
                navigatePopSelf()
            }
        executor.execute(io)
    }

    val actions = AuthRequestItem.Actions(
        id = "actions",
        denyText = translate(Res.string.auth_request_deny),
        confirmText = translate(Res.string.auth_request_confirm),
        onDeny = {
            respond(approve = false, successText = Res.string.auth_request_denied)
        },
        onConfirm = {
            respond(approve = true, successText = Res.string.auth_request_confirmed)
        },
    )

    val account = getAccounts()
        .first()
        .firstOrNull { it.id == accountId }
    val itemsFlow = authRequestReloads(
        accountIds = setOf(accountId),
        authRequestEvents = authRequestEvents,
        manualReloads = manualReloads.reloads,
    ).transformLatest {
        val request = getAuthRequestById(accountId, requestId)
            .attempt()
            .bind()
        manualReloads.onLoaded()

        val expirations = listOfNotNull(request.getOrNull()?.expirationDate)
        val itemsUntilExpired = renderUntilExpired(expirations) { now ->
            request
                .fold(
                    ifLeft = { e -> listOf(authRequestErrorItem(e, id = "error")) },
                    ifRight = { r ->
                        authRequestDetailItems(r, account, dateFormatter) +
                            authRequestStatusItems(r, now, actions)
                    },
                )
                .transformShapes()
                .toImmutableList()
        }
        emitAll(itemsUntilExpired)
    }
    return manualReloads.toState(itemsFlow)
}

/** The details in the order of the Bitwarden apps, plus the expiration. */
private suspend fun RememberStateFlowScope.authRequestDetailItems(
    request: DAuthRequest,
    account: DAccount?,
    dateFormatter: DateFormatter,
): List<AuthRequestItem> = listOfNotNull(
    AuthRequestItem.Header(
        id = "header",
        title = translate(Res.string.auth_request_header_title),
        text = account?.let {
            translate(Res.string.auth_request_header_text, it.username.orEmpty(), it.host)
        },
    ),
    AuthRequestItem.Field(
        id = "fingerprint",
        title = translate(Res.string.fingerprint_phrase),
        value = request.fingerprint,
        fingerprint = true,
    ),
    AuthRequestItem.Field(
        id = "device_type",
        title = translate(Res.string.auth_request_device_type),
        value = request.deviceType ?: translate(Res.string.auth_request_unknown_device),
    ),
    request.ipAddress?.let { ipAddress ->
        AuthRequestItem.Field(
            id = "ip_address",
            title = translate(Res.string.auth_request_ip_address),
            value = ipAddress,
        )
    },
    authRequestDateItem(
        id = "time",
        title = translate(Res.string.auth_request_time),
        instant = request.creationDate,
        dateFormatter = dateFormatter,
    ),
    authRequestDateItem(
        id = "expiration",
        title = translate(Res.string.auth_request_expiration),
        instant = request.expirationDate,
        dateFormatter = dateFormatter,
    ),
)

/** Offers the [actions] only while the server still accepts an answer. */
private suspend fun RememberStateFlowScope.authRequestStatusItems(
    request: DAuthRequest,
    now: Instant,
    actions: AuthRequestItem.Actions,
): List<AuthRequestItem> = when {
    request.isAnswered -> listOf(
        AuthRequestItem.Note(
            id = "answered",
            text = translate(Res.string.auth_request_answered_note),
        ),
    )

    request.isExpired(now) -> listOf(
        AuthRequestItem.Note(
            id = "expired",
            text = translate(Res.string.auth_request_expired_note),
        ),
    )

    else -> listOf(actions)
}

private fun authRequestDateItem(
    id: String,
    title: String,
    instant: Instant,
    dateFormatter: DateFormatter,
) = AuthRequestItem.Field(
    id = id,
    title = title,
    value = dateFormatter.formatDateTime(instant),
)

/**
 * Describes why the access requests could not be loaded. A denied
 * request is deleted by the server, so it is often not found.
 */
internal suspend fun RememberStateFlowScope.authRequestErrorItem(
    e: Throwable,
    id: String,
): AuthRequestItem {
    if (e.getHttpCode() == HttpStatusCode.NotFound.value) {
        return AuthRequestItem.Note(
            id = id,
            text = translate(Res.string.auth_request_not_found_note),
        )
    }

    val message = getErrorReadableMessage(e, this)
    return AuthRequestItem.Note(
        id = id,
        text = message.title,
    )
}
