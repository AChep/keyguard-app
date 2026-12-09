package com.artemchep.keyguard.desktop.ui.macos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.SwingDialog
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowScope
import androidx.compose.ui.window.WindowDecoration
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.desktop.ui.initPopupComposeDialog
import com.artemchep.keyguard.desktop.util.windowFocusLogPrefix
import com.artemchep.keyguard.platform.LocalWindowRev
import com.artemchep.keyguard.platform.WindowRev
import java.awt.Dialog.ModalityType
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JDialog
import org.koin.compose.koinInject

private const val MAC_POPUP_TAG = "MacPopupWindow"

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MacOwnerlessPopupComposeWindow(
    onCloseRequest: () -> Unit,
    state: WindowState,
    visible: Boolean,
    title: String,
    decoration: WindowDecoration,
    transparent: Boolean,
    resizable: Boolean,
    enabled: Boolean,
    focusable: Boolean,
    focusRequestKey: Any?,
    focusTag: String,
    focusRequestId: Any?,
    onFocusAcquired: () -> Unit,
    alwaysOnTop: Boolean,
    onPreviewKeyEvent: (KeyEvent) -> Boolean,
    onKeyEvent: (KeyEvent) -> Boolean,
    content: @Composable DialogWindowScope.() -> Unit,
) {
    val coroutineContext = rememberCoroutineScope().coroutineContext
    val currentState = rememberUpdatedState(state)
    val currentOnCloseRequest = rememberUpdatedState(onCloseRequest)

    // Log these: a popup that never shows leaves no other trace.
    val logRepository = koinInject<LogRepository>()
    val onProblem: (String) -> Unit = { message ->
        val prefix = windowFocusLogPrefix(focusTag, focusRequestId)
        logRepository.post(MAC_POPUP_TAG, "$prefix $message", LogLevel.WARNING)
    }
    val canShowPopup by rememberMacPopupOverlaySession(
        visible = visible,
        requestKey = focusRequestKey,
        onProblem = onProblem,
    )
    val popupVisible = visible && canShowPopup

    SwingDialog(
        visible = popupVisible,
        onPreviewKeyEvent = onPreviewKeyEvent,
        onKeyEvent = onKeyEvent,
        create = {
            ComposeDialog(
                owner = null as Window?,
                modalityType = ModalityType.MODELESS,
                coroutineContext = coroutineContext,
            ).apply {
                defaultCloseOperation = JDialog.DO_NOTHING_ON_CLOSE
                addWindowListener(
                    object : WindowAdapter() {
                        override fun windowClosing(e: WindowEvent?) {
                            currentOnCloseRequest.value()
                        }
                    },
                )
                addComponentListener(
                    object : ComponentAdapter() {
                        override fun componentResized(e: ComponentEvent) {
                            currentState.value.size = DpSize(width.dp, height.dp)
                        }

                        override fun componentMoved(e: ComponentEvent) {
                            currentState.value.position = WindowPosition(x.dp, y.dp)
                        }
                    },
                )
                initPopupComposeDialog(
                    decoration = decoration,
                    transparent = transparent,
                    resizable = resizable,
                    enabled = enabled,
                    focusable = focusable,
                    alwaysOnTop = alwaysOnTop,
                    type = Window.Type.NORMAL,
                )
            }
        },
        dispose = ComposeDialog::dispose,
        update = { dialog ->
            dialog.title = title
            dialog.isResizable = resizable
            dialog.isEnabled = enabled
            dialog.focusableWindowState = focusable
            dialog.isAlwaysOnTop = alwaysOnTop
            dialog.modalityType = ModalityType.MODELESS
            dialog.applyMacOwnerlessPopupState(
                state = state,
            )
        },
    ) {
        MacPopupOverlayEffect(
            visible = popupVisible && focusable,
            focusRequestKey = focusRequestKey,
            tag = focusTag,
            requestId = focusRequestId,
            onFocusAcquired = onFocusAcquired,
            onProblem = onProblem,
        )

        val windowRev = remember(focusRequestKey) {
            WindowRev.generateWindowRev()
        }
        CompositionLocalProvider(
            LocalWindowRev provides windowRev,
        ) {
            content()
        }
    }
}
