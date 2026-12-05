package com.artemchep.keyguard.desktop.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.window.WindowDecoration
import com.artemchep.keyguard.platform.Platform
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.Window
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

@OptIn(ExperimentalComposeUiApi::class)
class PopupComposeDialogTest {
    @Test
    fun `linux wayland sessions are detected in native and flatpak builds`() {
        listOf(false, true).forEach { isFlatpak ->
            assertTrue(
                resolveLinuxWaylandSession(
                    platform = Platform.Desktop.Linux(isFlatpak = isFlatpak),
                    sessionType = "wayland",
                ),
                "Flatpak: $isFlatpak",
            )
        }
    }

    @Test
    fun `other and unknown linux sessions are not wayland`() {
        listOf("x11", "tty", "unspecified", "", null).forEach { sessionType ->
            assertFalse(
                resolveLinuxWaylandSession(
                    platform = Platform.Desktop.Linux.native,
                    sessionType = sessionType,
                ),
                "Session type: $sessionType",
            )
        }
    }

    @Test
    fun `wayland session hints do not affect other platforms`() {
        listOf(
            Platform.Desktop.Windows,
            Platform.Desktop.MacOS.Jvm(majorVersion = 26),
            Platform.Desktop.Other,
        ).forEach { platform ->
            assertFalse(
                resolveLinuxWaylandSession(
                    platform = platform,
                    sessionType = "wayland",
                ),
                "Platform: $platform",
            )
        }
    }

    @Test
    fun `linux wayland approvals use an opaque normal window and generic popups stay popups`() {
        assumeFalse("Native window tests require a display", GraphicsEnvironment.isHeadless())
        var agent: ComposeDialog? = null
        var generic: ComposeDialog? = null
        try {
            EventQueue.invokeAndWait {
                // What a Linux Wayland session gets for an approval.
                agent = ComposeDialog().also { dialog ->
                    dialog.initPopupComposeDialog(
                        decoration = WindowDecoration.Undecorated(),
                        transparent = false,
                        resizable = false,
                        enabled = true,
                        focusable = true,
                        alwaysOnTop = true,
                        type = Window.Type.NORMAL,
                    )
                }
                generic = ComposeDialog().also { dialog ->
                    dialog.initPopupComposeDialog(
                        decoration = WindowDecoration.Undecorated(),
                        transparent = true,
                        resizable = false,
                        enabled = true,
                        focusable = true,
                        alwaysOnTop = true,
                    )
                }
            }
            assertEquals(Window.Type.NORMAL, agent!!.type)
            assertTrue(agent!!.isOpaque)
            assertEquals(Window.Type.POPUP, generic!!.type)
        } finally {
            EventQueue.invokeAndWait {
                agent?.dispose()
                generic?.dispose()
            }
        }
    }
}
