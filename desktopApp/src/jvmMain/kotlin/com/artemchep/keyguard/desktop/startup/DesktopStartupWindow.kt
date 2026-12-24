package com.artemchep.keyguard.desktop.startup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.artemchep.keyguard.presentation.startup.DesktopLaunchReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long a hidden app waits for a tray host before it shows the main window. */
internal val TRAY_HOST_GRACE = 10.seconds

/**
 * Returns once a hidden app needs its window: no tray host for [grace], because none
 * appeared or because the host was lost. A panel that restarts within [grace] keeps the
 * app hidden. `null` availability means not known yet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun Flow<Boolean?>.awaitTrayHostAbsence(grace: Duration = TRAY_HOST_GRACE) {
    // An unknown host that turns out absent keeps the grace that started with it.
    map { it == true }
        .distinctUntilChanged()
        .transformLatest { available ->
            if (!available) {
                delay(grace)
                emit(Unit)
            }
        }
        .first()
}

@Stable
internal class DesktopStartupWindow(initiallyVisible: Boolean) {
    var created by mutableStateOf(initiallyVisible)
        private set
    var visible by mutableStateOf(initiallyVisible)
        private set

    fun open() {
        created = true
        visible = true
    }

    fun close(closeToTray: Boolean, onExit: () -> Unit) {
        if (closeToTray) visible = false else onExit()
    }
}

@Composable
internal fun rememberDesktopStartupWindow(
    reason: DesktopLaunchReason,
    startInBackground: Flow<Boolean>,
    closeToTray: Boolean,
    /** Whether a tray host is available, `null` until known. */
    trayHost: Flow<Boolean?>,
    trayHostGrace: Duration = TRAY_HOST_GRACE,
    /** Brings a window that was minimized before it hid back to the front. */
    requestForeground: () -> Unit,
): DesktopStartupWindow {
    val state = remember { DesktopStartupWindow(reason.showsMainWindow(null) == true) }
    val currentTrayHost by rememberUpdatedState(trayHost)
    val currentRequestForeground by rememberUpdatedState(requestForeground)
    LaunchedEffect(reason, startInBackground) {
        val startInBackgroundValue = if (reason == DesktopLaunchReason.LOGIN) startInBackground.first() else null
        if (reason.showsMainWindow(startInBackgroundValue) == true) {
            state.open()
        } else if (reason.keepsProcessAlive) {
            // No tray host, or one lost before the first open: show the window, or the app is invisible.
            currentTrayHost.awaitTrayHostAbsence(trayHostGrace)
            if (!state.created) state.open()
        }
    }
    LaunchedEffect(closeToTray) {
        // Turning off the tray must not construct an unlock screen during a background start.
        if (!closeToTray && state.created) state.open()
    }
    LaunchedEffect(state) {
        // A window hidden in the tray has no way back once the host is gone for good.
        snapshotFlow { state.created && !state.visible }
            .collectLatest { hidden ->
                if (hidden) {
                    currentTrayHost.awaitTrayHostAbsence(trayHostGrace)
                    state.open()
                    currentRequestForeground()
                }
            }
    }
    return state
}

/** Keep this gate outside Window: visible=false still composes the main content. */
@Composable
internal fun DesktopStartupWindowHost(
    state: DesktopStartupWindow,
    closeToTray: Boolean,
    onExit: () -> Unit,
    window: @Composable (visible: Boolean, onClose: () -> Unit) -> Unit,
) {
    if (state.created) window(state.visible) { state.close(closeToTray, onExit) }
}
