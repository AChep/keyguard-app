package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.artemchep.keyguard.common.service.browser.ItemReceive
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.common.service.browser.beginReview
import com.artemchep.keyguard.common.service.browser.itemReceive
import com.artemchep.keyguard.di.LocalVaultSessionId
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.LeAddRoute
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope

@Composable
internal fun ItemReceiveRoute.produceItemReceiveState(): ItemReceive? {
    val koin = currentKoinScope()
    val currentSessionId = LocalVaultSessionId.current
    return produceScreenState<ItemReceive?>("item_receive", initial = null) {
        withContext(Dispatchers.Main.immediate) {
            if (!claimInvitation(currentSessionId)) {
                navigate(receiveExit(screenId))
                return@withContext flowOf(null)
            }
            val owner = koin.itemReceive(screenScope)
            screenScope.launch(Dispatchers.Main.immediate) {
                stopped.await()
                // A document picker can stop the activity while exporting an already received file.
                if (owner.state.value.stage != ReceiveStage.RECEIVED) owner.close()
            }
            screenScope.launch(Dispatchers.Main.immediate) {
                onHidden {
                    // The review may cover this entry. Removing it still cancels the screen scope.
                    if (owner.review.value == null) owner.close()
                }
            }
            flowOf(owner)
        }
    }
}

internal fun ItemReceiveRoute.receiveExit(
    screenId: String,
    retry: Boolean = false,
): NavigationIntent {
    val pop = NavigationIntent.PopById(screenId, exclusive = false)
    if (!retry) return pop
    return NavigationIntent.Composite(listOf(pop, NavigationIntent.NavigateToRoute(ItemReceiveRoute(sessionId))))
}

@Composable
internal fun ItemReceiveRoute.itemReceiveActions(
    owner: ItemReceive,
    save: ((Int) -> Unit)?,
): ReceiveActions {
    val controller = LocalNavigationController.current
    val screenId = LocalNavigationEntry.current.id
    val canSave by owner.canSave.collectAsState()
    fun review() {
        val review = owner.beginReview(screenId) ?: return
        val args = AddRoute.Args(
            behavior = AddRoute.Args.Behavior(autoShowKeyboard = false),
            received = review,
        )
        controller.queue(NavigationIntent.NavigateToRoute(LeAddRoute(args)))
    }

    return ReceiveActions(
        dismiss = {
            owner.close()
            controller.queue(receiveExit(screenId))
        },
        retry = {
            owner.close()
            controller.queue(receiveExit(screenId, retry = true))
        },
        verify = owner::verify,
        copy = owner::copy,
        toggle = owner::toggle,
        save = save,
        review = if (canSave) ::review else null,
    )
}
