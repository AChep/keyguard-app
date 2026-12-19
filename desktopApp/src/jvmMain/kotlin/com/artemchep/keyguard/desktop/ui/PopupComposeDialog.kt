package com.artemchep.keyguard.desktop.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.window.WindowDecoration
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import java.awt.Dialog.ModalityType
import java.awt.Window

/**
 * A Linux Wayland session, including XWayland. Other or unknown sessions
 * keep the default popup behavior.
 */
internal val isLinuxWaylandSession: Boolean by lazy {
    resolveLinuxWaylandSession(
        platform = CurrentPlatform,
        sessionType = System.getenv("XDG_SESSION_TYPE"),
    )
}

internal fun resolveLinuxWaylandSession(
    platform: Platform,
    sessionType: String?,
): Boolean = platform is Platform.Desktop.Linux && sessionType == "wayland"

/**
 * Let compositors manage approval windows in Linux Wayland sessions.
 */
internal val agentApprovalWindowType: Window.Type
    get() = if (isLinuxWaylandSession) Window.Type.NORMAL else Window.Type.POPUP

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
