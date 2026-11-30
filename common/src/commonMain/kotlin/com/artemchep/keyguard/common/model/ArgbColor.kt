package com.artemchep.keyguard.common.model

import kotlin.jvm.JvmInline

/**
 * A color as a packed 8-bit sRGB `0xAARRGGBB` value, independent of the
 * UI toolkit.
 */
@Suppress("MagicNumber") // Bit packing, and Compose's `Color.hsv` math kept identical.
@JvmInline
value class ArgbColor(
    val argb: Int,
) {
    /** The red component in the range `0..1`. */
    val red: Float get() = component(16)

    /** The green component in the range `0..1`. */
    val green: Float get() = component(8)

    /** The blue component in the range `0..1`. */
    val blue: Float get() = component(0)

    private fun component(shift: Int): Float =
        argb.ushr(shift).and(0xFF).toFloat() / 255f

    companion object {
        /**
         * Returns the color for the given HSV components: [hue] in `0..360`,
         * [saturation] and [value] in `0..1`.
         */
        fun hsv(
            hue: Float,
            saturation: Float,
            value: Float,
        ): ArgbColor {
            require(hue in 0f..360f && saturation in 0f..1f && value in 0f..1f) {
                "HSV ($hue, $saturation, $value) must be in range (0..360, 0..1, 0..1)"
            }
            val red = hsvToRgbComponent(5, hue, saturation, value)
            val green = hsvToRgbComponent(3, hue, saturation, value)
            val blue = hsvToRgbComponent(1, hue, saturation, value)
            val argb = (0xFF shl 24) or
                (red.toByteComponent() shl 16) or
                (green.toByteComponent() shl 8) or
                blue.toByteComponent()
            return ArgbColor(argb)
        }

        private fun hsvToRgbComponent(n: Int, h: Float, s: Float, v: Float): Float {
            val k = (n.toFloat() + h / 60f) % 6f
            return v - (v * s * maxOf(0f, minOf(k, 4 - k, 1f)))
        }

        private fun Float.toByteComponent(): Int =
            (coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    }
}
