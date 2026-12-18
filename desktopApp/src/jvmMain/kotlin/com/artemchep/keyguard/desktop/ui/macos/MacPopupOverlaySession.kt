package com.artemchep.keyguard.desktop.ui.macos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.jna.macos.macPopupOverlayManager
import com.artemchep.keyguard.platform.recordLogDebug
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val POPUP_SESSION_ATTEMPTS = 10
private val POPUP_SESSION_RETRY_DELAY = 100.milliseconds

/**
 * How long a popup waits for its overlay session before it shows without
 * one, so a failing or stuck activation-policy switch can't hide it.
 */
internal val POPUP_SESSION_FALLBACK_DELAY = 1.seconds

/**
 * Owns the macOS popup overlay activation-policy session for as long as the
 * popup is [visible]. Returns whether the popup may be shown: once the
 * session is held, or after [POPUP_SESSION_FALLBACK_DELAY] without one.
 *
 * @param onProblem Reports a session that does not start, in words safe to log.
 */
@Composable
internal fun rememberMacPopupOverlaySession(
    visible: Boolean,
    requestKey: Any? = visible,
    onProblem: (String) -> Unit = {},
    beginSession: suspend () -> AutoCloseable? = macPopupOverlayManager::beginPopupSession,
): State<Boolean> {
    val currentVisible = rememberUpdatedState(visible)
    val currentOnProblem = rememberUpdatedState(onProblem)
    val currentBeginSession = rememberUpdatedState(beginSession)
    val overlaySessionState = remember {
        mutableStateOf<AutoCloseable?>(null)
    }
    val showWithoutSession = remember { mutableStateOf(false) }
    val canShow = remember {
        derivedStateOf { overlaySessionState.value != null || showWithoutSession.value }
    }

    LaunchedEffect(visible) {
        showWithoutSession.value = false
        if (!visible) return@LaunchedEffect
        delay(POPUP_SESSION_FALLBACK_DELAY)
        if (overlaySessionState.value == null) {
            currentOnProblem.value("Shown without a macOS overlay session after $POPUP_SESSION_FALLBACK_DELAY")
            showWithoutSession.value = true
        }
    }

    LaunchedEffect(visible, requestKey) {
        if (!visible) {
            overlaySessionState.value?.close()
            overlaySessionState.value = null
            return@LaunchedEffect
        }
        if (overlaySessionState.value != null) return@LaunchedEffect

        var acquiredSession: AutoCloseable? = null
        try {
            repeat(POPUP_SESSION_ATTEMPTS) { attempt ->
                acquiredSession = currentBeginSession.value()
                // Native main-thread acquisition can finish after this effect is
                // cancelled. Leave ownership here so finally closes that session.
                currentCoroutineContext().ensureActive()
                val session = acquiredSession
                if (session != null) {
                    if (currentVisible.value) {
                        overlaySessionState.value = session
                        acquiredSession = null
                    }
                    if (attempt > 0) {
                        recordLogDebug {
                            "PopupComposeWindow acquired macOS popup overlay session after ${attempt + 1} attempts."
                        }
                    }
                    return@LaunchedEffect
                }
                if (attempt + 1 < POPUP_SESSION_ATTEMPTS) delay(POPUP_SESSION_RETRY_DELAY)
            }
            currentOnProblem.value("Failed to start a macOS overlay session after $POPUP_SESSION_ATTEMPTS attempts")
        } finally {
            acquiredSession?.close()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            overlaySessionState.value?.close()
            overlaySessionState.value = null
        }
    }

    return canShow
}
