package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import kotlin.test.Test
import kotlin.test.assertEquals

class KeyguardDefaultDeviceLabelTest {
    private val phone = Platform.Mobile.Android(isChromebook = false, isWatch = false, sdk = 34)

    private val watch = Platform.Mobile.Android(isChromebook = false, isWatch = true, sdk = 34)

    @Test
    fun `each platform names itself in its device record`() {
        assertEquals("android", phone.keyguardPlatformName())
        assertEquals("wear", watch.keyguardPlatformName())
        assertEquals("ios", Platform.Mobile.Ios.Native.keyguardPlatformName())
        assertEquals("macos", Platform.Desktop.MacOS.Native(majorVersion = 26).keyguardPlatformName())
        assertEquals("windows", Platform.Desktop.Windows.keyguardPlatformName())
        assertEquals("linux", Platform.Desktop.Linux(isFlatpak = true).keyguardPlatformName())
        assertEquals("desktop", Platform.Desktop.Other.keyguardPlatformName())
    }
}
