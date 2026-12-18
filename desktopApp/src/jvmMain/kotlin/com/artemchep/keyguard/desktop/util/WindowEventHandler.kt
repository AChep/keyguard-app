package com.artemchep.keyguard.desktop.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import java.awt.Desktop
import java.awt.desktop.AppReopenedListener

/**
 * A composable effect that listens for app reopened events.
 */
@Composable
fun AppReopenedListenerEffect(
    onAppReopened: () -> Unit,
) {
    val currentOnAppReopened by rememberUpdatedState(onAppReopened)
    DisposableEffect(Unit) {
        val desktop = getAwtDesktopOrNull(
            action = Desktop.Action.APP_EVENT_REOPENED,
        )
        var listener: AppReopenedListener? = null

        if (desktop != null) {
            listener = AppReopenedListener { currentOnAppReopened() }
            desktop.addAppEventListener(listener)
        }

        onDispose {
            listener?.let { desktop?.removeAppEventListener(it) }
        }
    }
}
