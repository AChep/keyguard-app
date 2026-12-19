package com.artemchep.keyguard.feature.authrequest

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.exception.noteRes
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAuthRequestById
import com.artemchep.keyguard.common.usecase.RefreshAuthRequests
import com.artemchep.keyguard.common.usecase.RespondToAuthRequest
import com.artemchep.keyguard.feature.auth.fingerprintPhraseItem
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account
import com.artemchep.keyguard.res.auth_request_confirm
import com.artemchep.keyguard.res.auth_request_confirmed
import com.artemchep.keyguard.res.auth_request_denied
import com.artemchep.keyguard.res.auth_request_deny
import com.artemchep.keyguard.res.auth_request_device
import com.artemchep.keyguard.res.auth_request_fingerprint_note
import com.artemchep.keyguard.res.auth_request_ip_address
import com.artemchep.keyguard.res.auth_request_requested
import com.artemchep.keyguard.res.auth_request_unknown_device
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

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
        refreshAuthRequests = get(),
        respondToAuthRequest = get(),
        dateFormatter = get(),
    )
}

@Composable
fun produceAuthRequestScreenState(
    accountId: AccountId,
    requestId: String,
    getAccounts: GetAccounts,
    getAuthRequestById: GetAuthRequestById,
    refreshAuthRequests: RefreshAuthRequests,
    respondToAuthRequest: RespondToAuthRequest,
    dateFormatter: DateFormatter,
): AuthRequestState = produceScreenState(
    key = "auth_request",
    initial = AuthRequestState(),
    args = arrayOf(
        accountId,
        requestId,
        getAccounts,
        getAuthRequestById,
        refreshAuthRequests,
        respondToAuthRequest,
        dateFormatter,
    ),
) {
    authRequestScreenStateProducer(
        accountId = accountId,
        requestId = requestId,
        getAccounts = getAccounts,
        getAuthRequestById = getAuthRequestById,
        refreshAuthRequests = refreshAuthRequests,
        respondToAuthRequest = respondToAuthRequest,
        dateFormatter = dateFormatter,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
suspend fun RememberStateFlowScope.authRequestScreenStateProducer(
    accountId: AccountId,
    requestId: String,
    getAccounts: GetAccounts,
    getAuthRequestById: GetAuthRequestById,
    refreshAuthRequests: RefreshAuthRequests,
    respondToAuthRequest: RespondToAuthRequest,
    dateFormatter: DateFormatter,
): Flow<AuthRequestState> {
    val executor = screenExecutor()
    val copyText = copier()
    val manualReloads = AuthRequestManualReloads(this, refreshAuthRequests(accountId))
    val denyText = translate(Res.string.auth_request_deny)
    val confirmText = translate(Res.string.auth_request_confirm)
    val answeredSink = MutableStateFlow(false)
    // Whether the answer being sent approves the request.
    val approveSink = MutableStateFlow(false)

    fun respond(
        request: DAuthRequest,
        approve: Boolean,
        successText: StringResource,
    ) {
        approveSink.value = approve
        val io = respondToAuthRequest(request, approve)
            .effectMap {
                answeredSink.value = true
                val message = ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = translate(successText),
                )
                message(message)
                navigatePopSelf()
            }
        executor.execute(io)
    }

    fun createActions(
        request: DAuthRequest,
    ) = AuthRequestItem.Actions(
        id = "actions",
        denyText = denyText,
        confirmText = confirmText,
        expirationDate = request.expirationDate,
        onDeny = {
            respond(request, approve = false, successText = Res.string.auth_request_denied)
        },
        onConfirm = {
            respond(request, approve = true, successText = Res.string.auth_request_confirmed)
        },
    )

    // The request as first loaded. The user compares its fingerprint
    // phrase, so the reloads may not swap its public key.
    var shownRequest: DAuthRequest? = null

    val account = getAccounts().first().firstOrNull { it.id == accountId }
    // An answer loads the requests again before the screen closes.
    // Keep the request as shown meanwhile, instead of flashing its
    // new state; a failed answer shows the new state after all.
    val isAnsweringFlow = combine(
        executor.isExecutingFlow,
        answeredSink,
    ) { executing, answered -> executing || answered }
    val itemsFlow = getAuthRequestById(accountId, requestId)
        .combine(isAnsweringFlow) { result, answering ->
            result.takeUnless { answering }
        }
        .filterNotNull()
        .transformLatest { result ->
            val shown = shownRequest
                ?: result.getOrNull()?.also { shownRequest = it }
            val expirations = listOfNotNull(shown?.expirationDate)
            val itemsUntilExpired = renderUntilExpired(expirations) { now ->
                result
                    .fold(
                        ifLeft = { e ->
                            listOf(authRequestErrorItem(e, id = "error"))
                        },
                        ifRight = { current ->
                            if (shown == null) {
                                // The request never showed up as pending,
                                // so there is nothing to compare.
                                return@fold listOfNotNull(
                                    authRequestStatusNote(DAuthRequest.Status.CLOSED),
                                )
                            }
                            authRequestDetailItems(shown, account, dateFormatter) +
                                AuthRequestItem.Section(id = "section") +
                                authRequestStatusItems(
                                    request = shown,
                                    status = shown.status(listOfNotNull(current), now),
                                    copyText = copyText,
                                    actions = ::createActions,
                                )
                        },
                    )
                    .transformShapes()
            }
            emitAll(itemsUntilExpired)
        }
        .withAnswer(
            answeringFlow = isAnsweringFlow,
            approveFlow = approveSink,
        )
    return manualReloads.toState(itemsFlow)
}

/** Shows on the actions which answer is being sent. */
private fun Flow<List<AuthRequestItem>>.withAnswer(
    answeringFlow: Flow<Boolean>,
    approveFlow: Flow<Boolean>,
): Flow<ImmutableList<AuthRequestItem>> = combine(
    this,
    answeringFlow,
    approveFlow,
) { items, answering, approve ->
    items
        .map { item ->
            if (item is AuthRequestItem.Actions) {
                item.copy(
                    denying = answering && !approve,
                    confirming = answering && approve,
                )
            } else {
                item
            }
        }
        .toImmutableList()
}

/** The account a request asks for, then the details of the requesting device. */
private suspend fun RememberStateFlowScope.authRequestDetailItems(
    request: DAuthRequest,
    account: DAccount?,
    dateFormatter: DateFormatter,
): List<AuthRequestItem> = listOfNotNull(
    account?.let {
        val username = it.username
        AuthRequestItem.Field(
            id = "account",
            icon = Icons.Outlined.AccountCircle,
            title = translate(Res.string.account),
            value = username ?: it.host,
            text = it.host.takeIf { username != null },
        )
    },
    AuthRequestItem.Table(
        id = "details",
        table = VaultViewItem.Table(
            id = "details",
            rows = listOfNotNull(
                VaultViewItem.Table.Row(
                    title = translate(Res.string.auth_request_device),
                    value = request.deviceType
                        ?: translate(Res.string.auth_request_unknown_device),
                ),
                request.ipAddress?.let { ipAddress ->
                    VaultViewItem.Table.Row(
                        title = translate(Res.string.auth_request_ip_address),
                        value = ipAddress,
                    )
                },
                VaultViewItem.Table.Row(
                    title = translate(Res.string.auth_request_requested),
                    value = dateFormatter.formatDateTime(request.creationDate),
                ),
            ),
        ),
    ),
)

/** The fingerprint phrase to compare, with the actions of the account screen. */
private suspend fun RememberStateFlowScope.authRequestFingerprintItem(
    request: DAuthRequest,
    copyText: CopyText,
) = AuthRequestItem.Fingerprint(
    id = "fingerprint",
    value = fingerprintPhraseItem(
        id = "fingerprint",
        actionIdPrefix = "auth_request.fingerprint",
        fingerprint = request.fingerprint,
        copyText = copyText,
    ),
)

/**
 * Offers the phrase to compare and the [actions] only while the server
 * still accepts an answer, otherwise tells why it does not.
 */
private suspend fun RememberStateFlowScope.authRequestStatusItems(
    request: DAuthRequest,
    status: DAuthRequest.Status,
    copyText: CopyText,
    actions: (DAuthRequest) -> AuthRequestItem.Actions,
): List<AuthRequestItem> {
    val note = authRequestStatusNote(status)
    if (note != null) {
        return listOf(note)
    }
    return listOf(
        authRequestFingerprintItem(request, copyText),
        AuthRequestItem.Hint(
            id = "fingerprint_note",
            text = translate(Res.string.auth_request_fingerprint_note),
        ),
        actions(request),
    )
}

/** Tells why the request can no longer be answered; `null` while it can. */
private suspend fun RememberStateFlowScope.authRequestStatusNote(
    status: DAuthRequest.Status,
): AuthRequestItem.Note? {
    val noteRes = status.noteRes
        ?: return null
    val type = when (status) {
        DAuthRequest.Status.EXPIRED -> SimpleNote.Type.WARNING
        DAuthRequest.Status.CHANGED -> SimpleNote.Type.ERROR
        else -> SimpleNote.Type.INFO
    }
    return AuthRequestItem.Note(
        id = status.name.lowercase(),
        text = translate(noteRes),
        type = type,
    )
}

/** Describes why the access requests could not be loaded. */
internal suspend fun RememberStateFlowScope.authRequestErrorItem(
    e: Throwable,
    id: String,
): AuthRequestItem {
    val message = getErrorReadableMessage(e, this)
    return AuthRequestItem.Note(
        id = id,
        text = message.title,
        type = SimpleNote.Type.ERROR,
    )
}
