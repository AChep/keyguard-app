package com.artemchep.keyguard.feature.colorpicker

import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.common.model.generateAccentColors
import com.artemchep.keyguard.common.util.toColorInt
import com.artemchep.keyguard.common.util.toHex
import kotlin.test.Test
import kotlin.test.assertEquals

class ColorPickerSelectionTest {
    @Test
    fun savedPaletteColorsKeepTheirSelection() {
        val length = 64
        repeat(length) { index ->
            val colors = generateAccentColors(hue = 360f * index / length)
            for (color in listOf(colors.light, colors.dark)) {
                // Colors are stored as hex strings.
                val restored = ArgbColor(color.toHex().toColorInt())
                assertEquals(index, colorPickerSelectedIndex(restored, length), "Swatch $index")
            }
        }
    }

    @Test
    fun hueNearFullCircleSelectsRed() {
        assertEquals(0, colorPickerSelectedIndex(ArgbColor.hsv(359.9f, 0.5f, 0.8f), 64))
    }
}
