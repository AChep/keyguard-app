package com.artemchep.keyguard.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.WindowDecoration
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.KeyguardPopupScaffold
import com.artemchep.keyguard.KeyguardWindowEssentials
import com.artemchep.keyguard.LocalAppMode
import com.artemchep.keyguard.common.service.quicksearch.QuickSearchWindowState
import com.artemchep.keyguard.desktop.util.awaitHidden
import com.artemchep.keyguard.feature.home.vault.quicksearch.LocalQuickSearchActivationRevision
import com.artemchep.keyguard.feature.home.vault.quicksearch.LocalQuickSearchAutotype
import com.artemchep.keyguard.feature.home.vault.quicksearch.LocalQuickSearchDismiss
import com.artemchep.keyguard.feature.home.vault.quicksearch.QuickSearchAppRoute
import com.artemchep.keyguard.feature.home.vault.quicksearch.QuickSearchAutotypePayload
import com.artemchep.keyguard.feature.navigation.LocalNavigationStore
import com.artemchep.keyguard.feature.navigation.NavigationNode
import com.artemchep.keyguard.feature.navigation.NavigationSaveRoutersOnDispose
import com.artemchep.keyguard.feature.navigation.NavigationStore
import com.artemchep.keyguard.feature.navigation.keyboard.isPlainEscape
import com.artemchep.keyguard.platform.lifecycle.LePlatformLifecycleProvider
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.ic_keyguard
import com.artemchep.keyguard.ui.LocalWindowSystemPrompts
import com.artemchep.keyguard.ui.WindowSystemPrompts
import com.artemchep.keyguard.ui.theme.KeyguardTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ApplicationScope.QuickSearchWindow(
    processLifecycleProvider: LePlatformLifecycleProvider,
    windowState: QuickSearchWindowState,
    onDismissRequest: () -> Unit,
    onAutotype: ((QuickSearchAutotypePayload, String, suspend () -> Boolean) -> Unit)? = null,
) {
    // Outlives the window: the next window starts with the screens,
    // the query and the selection that this one was closed with.
    val navigationStore = remember {
        NavigationStore()
    }
    // There is a window only while it is on screen. A hidden window is
    // never drawn, so its composition waits for a frame that does not
    // come, and until then Compose keeps every state that changes in
    // the app, together with the screens these states belong to.
    if (!windowState.visible) {
        return
    }

    val updatedOnDismissRequest by rememberUpdatedState(onDismissRequest)
    var activationRevision by remember(windowState.requestRevision) {
        mutableStateOf(windowState.requestRevision)
    }

    PopupComposeWindow(
        onCloseRequest = updatedOnDismissRequest,
        title = "Quick Search",
        state = rememberWindowState(
            size = DpSize(720.dp, 560.dp),
            position = WindowPosition(Alignment.Center),
        ),
        decoration = WindowDecoration.Undecorated(),
        transparent = true,
        alwaysOnTop = true,
        resizable = false,
        focusRequestKey = windowState.requestRevision,
        focusTag = "QuickSearchWindow",
        onFocusAcquired = { activationRevision += 1 },
        icon = painterResource(Res.drawable.ic_keyguard),
        onKeyEvent = { event ->
            if (event.isPlainEscape) {
                updatedOnDismissRequest()
                true
            } else {
                false
            }
        },
    ) {
        val systemPrompts = remember {
            WindowSystemPrompts()
        }
        DismissOnFocusLossEffect(
            window = window,
            systemPrompts = systemPrompts,
            requestRevision = windowState.requestRevision,
            onActivated = { activationRevision += 1 },
            onDismissRequest = updatedOnDismissRequest,
        )

        KeyguardWindowEssentials(
            processLifecycleProvider = processLifecycleProvider,
            onMinimizeRequest = updatedOnDismissRequest, // close on minimize
        ) {
            KeyguardTheme {
                KeyguardPopupScaffold {
                    val autotype = remember(onAutotype, window) {
                        onAutotype?.let { perform ->
                            { payload: QuickSearchAutotypePayload, sessionId: String ->
                                perform(payload, sessionId) {
                                    withContext(Dispatchers.Main) { updatedOnDismissRequest() }
                                    // Wait for the actual OS window to hide, not just the Compose state change.
                                    window.awaitHidden(tag = "QuickSearchWindow")
                                }
                            }
                        }
                    }
                    CompositionLocalProvider(
                        LocalQuickSearchAutotype provides autotype,
                        LocalWindowSystemPrompts provides systemPrompts,
                    ) {
                        QuickSearchWindowContent(
                            navigationStore = navigationStore,
                            activationRevision = activationRevision,
                            onDismissRequest = updatedOnDismissRequest,
                        )
                    }
                }
            }
        }
    }
}

/**
 * How long the window waits for the OS to give the focus
 * back after an OS prompt has ended.
 */
private val PromptFocusReturnGrace = 500.milliseconds

/**
 * Closes the window once the user leaves it, but not
 * while the window has handed its focus to an OS prompt.
 */
@Composable
private fun DismissOnFocusLossEffect(
    window: Window,
    systemPrompts: WindowSystemPrompts,
    requestRevision: Int,
    onActivated: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val updatedOnActivated by rememberUpdatedState(onActivated)
    val updatedOnDismissRequest by rememberUpdatedState(onDismissRequest)
    val focusLoss = remember(requestRevision) {
        DismissOnFocusLoss()
    }
    DisposableEffect(window, focusLoss) {
        val activationListener = object : WindowAdapter() {
            override fun windowActivated(e: WindowEvent?) {
                focusLoss.onActivated()
                updatedOnActivated()
            }
        }
        val listener = object : WindowFocusListener {
            override fun windowGainedFocus(e: WindowEvent?) {
                focusLoss.onFocusGained()
            }

            override fun windowLostFocus(e: WindowEvent?) {
                if (focusLoss.onFocusLost(promptActive = systemPrompts.isActive)) {
                    updatedOnDismissRequest()
                }
            }
        }
        window.addWindowListener(activationListener)
        window.addWindowFocusListener(listener)
        onDispose {
            window.removeWindowListener(activationListener)
            window.removeWindowFocusListener(listener)
        }
    }
    LaunchedEffect(focusLoss, systemPrompts) {
        // A new prompt cancels the wait for the previous one.
        systemPrompts.active.collectLatest { active ->
            if (active) {
                return@collectLatest
            }
            // The OS gives the focus back to the owner of the prompt
            // by itself. Do not take it back: the user might have
            // switched to another app while the prompt was up.
            delay(PromptFocusReturnGrace)
            if (focusLoss.shouldDismissAfterGrace(promptActive = systemPrompts.isActive)) {
                updatedOnDismissRequest()
            }
        }
    }
}

@Composable
private fun QuickSearchWindowContent(
    navigationStore: NavigationStore,
    activationRevision: Int,
    onDismissRequest: () -> Unit,
) {
    CompositionLocalProvider(
        LocalAppMode provides AppMode.QuickSearch,
        LocalQuickSearchDismiss provides onDismissRequest,
        LocalQuickSearchActivationRevision provides activationRevision,
        // A store of its own, so that the window recovers its
        // navigation state independently of the main window.
        LocalNavigationStore provides navigationStore,
    ) {
        NavigationNode(
            id = "App:QuickSearch",
            route = QuickSearchAppRoute,
        )
        // After the node: it has to run while the routers are attached.
        NavigationSaveRoutersOnDispose(navigationStore)
    }
}
