package com.artemchep.keyguard.feature.keyguard

import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.service.vault.VaultSession
import com.artemchep.keyguard.common.usecase.UnlockUseCase
import com.artemchep.keyguard.di.VaultSessionContent
import com.artemchep.keyguard.feature.keyguard.main.MainRoute
import com.artemchep.keyguard.feature.keyguard.setup.SetupRoute
import com.artemchep.keyguard.feature.keyguard.unlock.UnlockRoute
import com.artemchep.keyguard.feature.loading.LoadingScreen
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.LocalNavigationHost
import com.artemchep.keyguard.feature.navigation.LocalNavigationStore
import com.artemchep.keyguard.feature.navigation.NavigationNode
import com.artemchep.keyguard.platform.leIme
import com.artemchep.keyguard.platform.leNavigationBars
import com.artemchep.keyguard.platform.lifecycle.LocalLifecycleStateFlow
import com.artemchep.keyguard.platform.lifecycle.flowWithLifecycle
import com.artemchep.keyguard.ui.ToastMessageHost
import com.artemchep.keyguard.ui.theme.Dimen
import kotlin.time.Instant
import org.koin.compose.koinInject

val LocalAuthScreen = staticCompositionLocalOf {
    AuthScreen(
        reason = null,
    )
}

data class AuthScreen(
    val reason: TextHolder?,
    val style: Style = Style.FULL_SCREEN,
    val onCancel: (() -> Unit)? = null,
    val expiresAt: Instant? = null,
) {
    enum class Style {
        FULL_SCREEN,
        DIALOG,
    }
}

@Composable
fun AppScreen() {
    ManualAppScreen { vaultState ->
        when (vaultState) {
            is VaultState.Create -> ManualAppScreenOnCreate(vaultState)
            is VaultState.Unlock -> ManualAppScreenOnUnlock(vaultState)
            is VaultState.Loading -> ManualAppScreenOnLoading(vaultState)
            is VaultState.Main -> VaultNavigationContent(vaultState.session) { MainNavigationNode() }
        }
    }
}

//
// Internals
//

@Composable
fun ManualAppScreenOnCreate(
    state: VaultState.Create,
) {
    val route = remember(state) {
        SetupRoute(
            createVaultWithMasterPassword = state.createWithMasterPassword,
            createVaultWithMasterPasswordAndBiometric = state.createWithMasterPasswordAndBiometric,
        )
    }
    NavigationNode(
        id = "setup",
        route = route,
    )
}

@Composable
fun ManualAppScreenOnUnlock(
    state: VaultState.Unlock,
) {
    val route = remember(state) {
        UnlockRoute(
            unlockVaultByMasterPassword = state.unlockWithMasterPassword,
            unlockVaultByBiometric = state.unlockWithBiometric,
            unlockVaultByYubiKey = state.unlockWithYubiKey,
            unlockVaultByFido2 = state.unlockWithFido2,
            autoPrompt = state.autoPrompt,
            lockInfo = state.lockInfo,
        )
    }
    NavigationNode(
        id = "unlock",
        route = route,
    )
}

@Composable
fun ManualAppScreenOnLoading(
    state: VaultState.Loading,
) = ManualAppScreenOnLoading()

@Composable
fun ManualAppScreenOnLoading() {
    LoadingScreen()
}

@Composable
fun ManualAppScreenOnMain(
    state: VaultState.Main,
) {
    VaultSessionContent(state.session) { MainNavigationNode() }
}

@Composable
private fun MainNavigationNode() {
    NavigationNode(
        id = "main",
        route = MainRoute,
    )
}

@Composable
internal fun VaultNavigationContent(
    session: VaultSession,
    content: @Composable () -> Unit,
) {
    VaultSessionContent(session) {
        content()

        // Retirement can dispose the vault before the unlock screen gets a frame.
        // Register last so we save the routers before they detach, in reverse disposal order.
        val host = LocalNavigationHost.current
        val store = LocalNavigationStore.current
        DisposableEffect(session, host, store) {
            onDispose {
                if (!session.active.value) host.saveRouters(store)
            }
        }
    }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun ManualAppScreen(
    toastHost: @Composable BoxScope.() -> Unit = {
        val insets = WindowInsets.leNavigationBars
            .union(WindowInsets.leIme)
            .asPaddingValues()
        ToastMessageHost(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(insets)
                .widthIn(max = 300.dp),
        )
    },
    content: @Composable BoxScope.(VaultState) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        var appState by remember {
            mutableStateOf<VaultState>(VaultState.Loading)
        }

        val appViewModel = koinInject<UnlockUseCase>()
        val lifecycleFlow = LocalLifecycleStateFlow
        LaunchedEffect(appViewModel, lifecycleFlow) {
            appViewModel()
                .flowWithLifecycle(lifecycleFlow)
                .collect { state ->
                    if (state != appState) {
                        appState = state
                    }
                }
        }

        val transition = updateTransition(appState)
        transition.Crossfade(
            modifier = Modifier,
            animationSpec = tween(),
            contentKey = { it::class },
        ) { state ->
            content(state)
        }

        toastHost()
    }
}
