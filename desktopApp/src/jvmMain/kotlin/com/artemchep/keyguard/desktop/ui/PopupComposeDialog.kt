package com.artemchep.keyguard.desktop.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.window.WindowDecoration
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import java.awt.Dialog.ModalityType
import java.awt.Window

/**
 * Let compositors manage approval windows in Linux Wayland sessions, including
 * XWayland, and avoid undecorated transparent dialogs that can stall and fail
 * to map there. Preserve undecorated transparent popups elsewhere.
 */
private val isCurrentLinuxWaylandSession: Boolean by lazy {
    isLinuxWaylandSession(
        platform = CurrentPlatform,
        sessionType = System.getenv("XDG_SESSION_TYPE"),
    )
}

internal val agentApprovalWindowType: Window.Type by lazy {
    resolveAgentApprovalWindowType(
        platform = CurrentPlatform,
        sessionType = System.getenv("XDG_SESSION_TYPE"),
    )
}

@OptIn(ExperimentalComposeUiApi::class)
internal val agentApprovalWindowDecoration: WindowDecoration by lazy {
    if (isCurrentLinuxWaylandSession) WindowDecoration.SystemDefault else WindowDecoration.Undecorated()
}

internal val agentApprovalWindowTransparent: Boolean by lazy {
    !isCurrentLinuxWaylandSession
}

internal fun resolveAgentApprovalWindowType(
    platform: Platform,
    sessionType: String?,
): Window.Type = if (isLinuxWaylandSession(platform, sessionType)) {
    Window.Type.NORMAL
} else {
    Window.Type.POPUP
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun resolveAgentApprovalWindowDecoration(
    platform: Platform,
    sessionType: String?,
): WindowDecoration = if (isLinuxWaylandSession(platform, sessionType)) {
    WindowDecoration.SystemDefault
} else {
    WindowDecoration.Undecorated()
}

internal fun resolveAgentApprovalWindowTransparent(
    platform: Platform,
    sessionType: String?,
): Boolean = !isLinuxWaylandSession(platform, sessionType)

private fun isLinuxWaylandSession(
    platform: Platform,
    sessionType: String?,
): Boolean = platform is Platform.Desktop.Linux && sessionType == "wayland"

@OptIn(ExperimentalComposeUiApi::class)
internal fun ComposeDialog.initPopupComposeDialog(
    decoration: WindowDecoration,
    transparent: Boolean,
    resizable: Boolean,
    enabled: Boolean,
    focusable: Boolean,
    alwaysOnTop: Boolean,
    type: Window.Type = Window.Type.POPUP,
) {
    this.type = type
    isUndecorated = decoration != WindowDecoration.SystemDefault
    isTransparent = transparent
    isResizable = resizable
    isEnabled = enabled
    focusableWindowState = focusable
    isAlwaysOnTop = alwaysOnTop
    modalityType = ModalityType.MODELESS

    if (focusable) {
        isFocusable = true
        focusableWindowState = true
        isAutoRequestFocus = true
    }
}
