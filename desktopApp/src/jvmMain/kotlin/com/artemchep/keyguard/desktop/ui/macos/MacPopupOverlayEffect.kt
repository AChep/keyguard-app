package com.artemchep.keyguard.desktop.ui.macos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.window.DialogWindowScope
import com.artemchep.jna.macos.macPopupOverlayManager
import com.artemchep.keyguard.desktop.util.requestFocusWithRetry
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.awt.EventQueue
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun DialogWindowScope.MacPopupOverlayEffect(
    visible: Boolean,
    focusRequestKey: Any?,
    tag: String,
    requestId: Any?,
    onFocusAcquired: () -> Unit,
    onProblem: (String) -> Unit,
) {
    val updatedOnFocusAcquired by rememberUpdatedState(onFocusAcquired)
    val updatedOnProblem by rememberUpdatedState(onProblem)

    LaunchedEffect(window, visible, focusRequestKey) {
        if (!visible) return@LaunchedEffect

        // Wait till the native window handle becomes available.
        val windowHandle = window.awaitMacPopupWindowHandle()
        if (windowHandle == 0L) {
            updatedOnProblem("Failed to get the native window to apply the macOS overlay to")
            return@LaunchedEffect
        }

        val applied = macPopupOverlayManager.applyOverlayAndWait(
            windowHandle = windowHandle,
            makeKeyWindow = true,
        )
        if (applied == null) {
            updatedOnProblem("Failed to apply the macOS overlay")
            return@LaunchedEffect
        }

        if (!applied) {
            updatedOnProblem("Applied the macOS overlay, but the window could not become key")
        }

        // The overlay already activated the application and ordered the native
        // window. Only acquire AWT keyboard focus here.
        val focusAcquired = window.requestFocusWithRetry(
            tag = tag,
            requestId = requestId,
            bringToFront = false,
        )
        if (focusAcquired) updatedOnFocusAcquired()
    }
}

private suspend fun ComposeDialog.awaitMacPopupWindowHandle(): Long {
    repeat(10) {
        val nativeWindowHandle = nativeWindowHandleOrZeroOnEdt()
        if (nativeWindowHandle != 0L) {
            return nativeWindowHandle
        }

        delay(10L.milliseconds)
    }
    return 0L
}

private suspend fun ComposeDialog.nativeWindowHandleOrZeroOnEdt(): Long =
    runOnEdt {
        if (isDisplayable && isVisible) {
            windowHandle
        } else {
            0L
        }
    }

private suspend fun <T> runOnEdt(
    block: () -> T,
): T {
    if (EventQueue.isDispatchThread()) {
        return block()
    }

    return suspendCancellableCoroutine { continuation ->
        EventQueue.invokeLater {
            val result = runCatching(block)
            if (continuation.isActive) {
                continuation.resumeWith(result)
            }
        }
    }
}
