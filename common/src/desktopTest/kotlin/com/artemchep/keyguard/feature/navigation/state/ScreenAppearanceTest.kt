package com.artemchep.keyguard.feature.navigation.state

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import com.artemchep.keyguard.ui.theme.toScreenAppearance
import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenAppearanceTest {
    @Test
    fun `light matches the default light color scheme`() {
        assertEquals(lightColorScheme().toScreenAppearance(), ScreenAppearance.Light)
    }

    @Test
    fun `dark matches the default dark color scheme`() {
        assertEquals(darkColorScheme().toScreenAppearance(), ScreenAppearance.Dark)
    }
}
