package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.artemchep.keyguard.common.service.browser.ItemReceive
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.LocalNavigationRouter
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.ui.KeepScreenOnEffect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.yield

internal class ItemReceiveRoute(internal val sessionId: String) : Route {
    private var claimed = false
    private val presentations = MutableStateFlow(0)
    internal val stopped = CompletableDeferred<Unit>()

    // A lock can restore this route with a fresh screen scope. Only an explicit Retry gets a new invitation.
    internal fun claimInvitation(currentSessionId: String?): Boolean {
        if (claimed || stopped.isCompleted || currentSessionId != sessionId) return false
        claimed = true
        return presentations.value > 0
    }

    internal fun attach(): () -> Unit {
        presentations.value++
        return { presentations.value-- }
    }

    internal suspend fun onHidden(close: () -> Unit) {
        presentations.collect { count ->
            if (count == 0) {
                // A pane change can replace one composition with another in the same frame.
                yield()
                if (presentations.value == 0) close()
            }
        }
    }

    @Composable
    internal fun ObservePresentation() {
        DisposableEffect(this) {
            val detach = attach()
            onDispose(detach)
        }
        // The state producer may still be starting when the activity goes into the background.
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stopped.complete(Unit) }
    }

    @Composable
    override fun Content() {
        ObservePresentation()
        val owner = produceItemReceiveState() ?: return
        val view by owner.state.collectAsState()
        val seconds by owner.seconds.collectAsState()
        val top = LocalNavigationRouter.current.value.lastOrNull() === LocalNavigationEntry.current
        ReleaseReturnedReview(owner, top)
        // Hiding the window always conceals values. A system save dialog may briefly stop the activity.
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(owner, focused) {
            if (!focused) owner.mask()
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { owner.mask() }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { owner.mask() }
        if (view.stage !in setOf(ReceiveStage.RECEIVED, ReceiveStage.CLEARED, ReceiveStage.FAILED)) {
            KeepScreenOnEffect()
        }
        // Keep the document-result launcher registered if the vault locks behind the picker.
        val save = rememberReceiveSave(owner).takeIf { view.stage == ReceiveStage.RECEIVED && view.files.isNotEmpty() }
        ItemReceiveContent(view, seconds, itemReceiveActions(owner, save))
    }
}

@Composable
internal fun ReleaseReturnedReview(
    owner: ItemReceive,
    top: Boolean,
) {
    // Back can pop the editor before its first frame. In that case the receiver
    // is still on top and only the borrow has changed since the last composition.
    val review by owner.review.collectAsState()
    LaunchedEffect(review, top) {
        if (top) review?.close()
    }
}
