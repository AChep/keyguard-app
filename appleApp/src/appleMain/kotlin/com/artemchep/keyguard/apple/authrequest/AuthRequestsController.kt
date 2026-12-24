package com.artemchep.keyguard.apple.authrequest

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.completeOnPop
import com.artemchep.keyguard.apple.core.newHeadlessStateFlowScope
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.apple.dialog.DialogController
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.authrequest.AuthRequestState
import com.artemchep.keyguard.feature.authrequest.authRequestScreenStateProducer
import com.artemchep.keyguard.feature.authrequest.authRequestsScreenStateProducer
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koin.core.scope.Scope

/** The pending access requests of an account and the answer to one of them. */
internal class AuthRequestsController(
    private val ctx: CoreContext,
    private val dialogController: DialogController,
) {
    /**
     * Defaults to the dialog-only interceptor; [CoreControllers] late-binds it to the
     * navigation stack, so a request of the list pushes its details.
     */
    var navigationInterceptorProvider: (Scope) -> ((NavigationIntent) -> Boolean) =
        { sessionKoin -> dialogController.navigationInterceptor(sessionKoin = sessionKoin) }

    fun makeListSession(
        accountId: String,
    ): AuthRequestSession = AuthRequestSession { publish, _ ->
        val leContext = ctx.koin.get<LeContext>()
        ctx.launchSessionObserver(
            onLocked = {
                publish(AuthRequestScreenSnapshot.empty, emptyMap())
            },
        ) { vault ->
            val producerScope = this
            val producerFlow = with(vault.sessionKoin) {
                ctx.koin.newHeadlessStateFlowScope(
                    "auth_requests",
                    producerScope,
                    navigationInterceptorProvider(vault.sessionKoin),
                )
                    .authRequestsScreenStateProducer(
                        accountId = AccountId(accountId),
                        getAuthRequests = get(),
                        refreshAuthRequests = get(),
                    )
            }
            producerFlow.publishTo(leContext, publish)
        }
    }

    /**
     * The request pops itself once answered. The session claims that pop and finishes, so
     * Swift dismisses its own screen: the stack would pop the top of the current tab instead.
     */
    fun makeDetailSession(
        accountId: String,
        requestId: String,
    ): AuthRequestSession = AuthRequestSession { publish, finish ->
        val leContext = ctx.koin.get<LeContext>()
        ctx.launchSessionObserver(onLocked = finish) { vault ->
            val producerScope = this
            val popSelf = producerScope.completeOnPop(ctx.scope, finish)
            val stack = navigationInterceptorProvider(vault.sessionKoin)
            val producerFlow = with(vault.sessionKoin) {
                ctx.koin.newHeadlessStateFlowScope(
                    "auth_request",
                    producerScope,
                    navigationInterceptor = { intent -> popSelf(intent) || stack(intent) },
                )
                    .authRequestScreenStateProducer(
                        accountId = AccountId(accountId),
                        requestId = requestId,
                        getAccounts = get(),
                        getAuthRequestById = get(),
                        refreshAuthRequests = get(),
                        respondToAuthRequest = get(),
                        dateFormatter = get(),
                    )
            }
            producerFlow.publishTo(leContext, publish)
        }
    }
}

private suspend fun Flow<AuthRequestState>.publishTo(
    leContext: LeContext,
    publish: (AuthRequestScreenSnapshot, Map<String, () -> Unit>) -> Unit,
) = this
    .map { state ->
        val actionHandlers = LinkedHashMap<String, () -> Unit>()
        val snapshot = state.toSnapshot(leContext, actionHandlers)
        snapshot to actionHandlers
    }
    .collectOnMain { (snapshot, actionHandlers) ->
        publish(snapshot, actionHandlers)
    }
