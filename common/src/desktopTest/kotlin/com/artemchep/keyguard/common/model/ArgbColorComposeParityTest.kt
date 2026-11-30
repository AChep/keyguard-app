package com.artemchep.keyguard.common.model

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.artemchep.keyguard.common.util.toHex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * [ArgbColor] replaced Compose's [Color] in the domain models; the accent
 * colors and the stored avatar colors must not change because of it.
 */
class ArgbColorComposeParityTest {
    @Test
    fun `hsv matches Compose across the hue and saturation range`() {
        var hue = 0f
        while (hue <= 360f) {
            var saturation = 0f
            while (saturation <= 1f) {
                assertHsvParity(hue, saturation, value = 0.8f)
                saturation += 0.05f
            }
            hue += 0.5f
        }
    }

    @Test
    fun `hsv matches Compose for the seeded and picker hues`() {
        listOf(DEFAULT_HUE, 0.7f).forEach { saturation ->
            for (index in 0 until 60) {
                assertHsvParity(index * 6f, saturation, value = 0.8f)
            }
            for (index in 0 until 64) {
                assertHsvParity(360f * index.toFloat() / 64f, saturation, value = 0.8f)
            }
        }
    }

    @Test
    fun `hsv rejects the ranges Compose rejects`() {
        assertFailsWith<IllegalArgumentException> { Color.hsv(-1f, 0.5f, 0.5f) }
        assertFailsWith<IllegalArgumentException> { ArgbColor.hsv(-1f, 0.5f, 0.5f) }
        assertFailsWith<IllegalArgumentException> { ArgbColor.hsv(361f, 0.5f, 0.5f) }
        assertFailsWith<IllegalArgumentException> { ArgbColor.hsv(0f, 1.5f, 0.5f) }
    }

    @Test
    fun `components match Compose`() {
        val random = Random(42)
        repeat(1_000) {
            val argb = random.nextInt()
            val expected = Color(argb)
            val actual = ArgbColor(argb)
            assertEquals(expected.red, actual.red)
            assertEquals(expected.green, actual.green)
            assertEquals(expected.blue, actual.blue)
        }
    }

    @Test
    fun `toHex drops the alpha and uses upper case`() {
        assertEquals("#3A7BFF", ArgbColor(0x803A7BFF.toInt()).toHex())
        assertEquals("#000000", ArgbColor(0xFF000000.toInt()).toHex())
    }

    private fun assertHsvParity(hue: Float, saturation: Float, value: Float) {
        val expected = Color.hsv(hue, saturation, value).toArgb()
        val actual = ArgbColor.hsv(hue, saturation, value).argb
        assertEquals(expected, actual, "HSV ($hue, $saturation, $value)")
    }
}
