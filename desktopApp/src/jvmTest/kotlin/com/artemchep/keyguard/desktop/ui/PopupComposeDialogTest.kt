package com.artemchep.keyguard.desktop.ui

import com.artemchep.keyguard.platform.Platform
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
}
