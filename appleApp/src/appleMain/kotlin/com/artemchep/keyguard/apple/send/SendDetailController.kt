package com.artemchep.keyguard.apple.send

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.newDetailStateFlowScope
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.apple.dialog.DialogController
import com.artemchep.keyguard.apple.model.collectDetailOnMain
import com.artemchep.keyguard.apple.model.shareDetailState
import com.artemchep.keyguard.apple.vault.appleCipherLinkInfoExtractors
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.send.view.SendViewState
import com.artemchep.keyguard.feature.send.view.sendViewScreenStateProducer
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.koin.core.scope.Scope

internal class SendDetailController(
    private val ctx: CoreContext,
    private val dialogController: DialogController,
) {
    /**
     * Defaults to the dialog interceptor for attachment-preview routes; [CoreControllers] late-binds it to the
     * navigation stack's composed interceptor so the "edit" action's `SendAddRoute` reaches the stack, which
     * opens the native edit sheet, instead of being dropped.
     */
    var navigationInterceptorProvider: (Scope) -> ((NavigationIntent) -> Boolean) =
        { sessionKoin -> dialogController.navigationInterceptor(sessionKoin = sessionKoin) }

    fun makeSession(
        itemId: String,
        accountId: String,
    ): SendDetailSession = SendDetailSession { publish, publishTotp ->
        val leContext = ctx.koin.get<LeContext>()
        ctx.launchSessionObserver(
            onLocked = {
                publish(SendDetailSnapshot.empty, SendDetailActions())
                publishTotp(null)
            },
        ) { state ->
            val producerScope = this
            val interceptor = navigationInterceptorProvider(state.sessionKoin)
            val states = sendViewStateFlow(producerScope, state.sessionKoin, itemId, accountId, interceptor)
                .shareDetailState(producerScope)
            launch {
                states.sendDetailTotp().collectOnMain(publishTotp)
            }
            states.sendDetailSnapshots(leContext)
                .collectDetailOnMain { (snapshot, actions) ->
                    publish(snapshot, actions)
                }
        }
    }

    private suspend fun sendViewStateFlow(
        scope: CoroutineScope,
        sessionKoin: Scope,
        itemId: String,
        accountId: String,
        interceptor: (NavigationIntent) -> Boolean,
    ): Flow<SendViewState> = with(sessionKoin) {
        sendViewScreenStateProducer(
            screen = ctx.koin.newDetailStateFlowScope(
                sessionKoin = this,
                name = "send_view",
                scope = scope,
                navigationInterceptor = interceptor,
            ),
            linkInfoExtractors = ctx.koin.appleCipherLinkInfoExtractors(),
            sendId = itemId,
            accountId = accountId,
        )
    }
}
