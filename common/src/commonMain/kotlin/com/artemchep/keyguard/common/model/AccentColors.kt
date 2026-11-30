package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.common.util.hash.FNV

const val DEFAULT_HUE = 0.8f

data class AccentColors(
    val light: ArgbColor,
    val dark: ArgbColor,
)

fun generateAccentColorsByAccountId(
    accountId: String,
) = generateAccentColors(
    seed = accountId,
    saturation = 0.7f, // similar to what Bitwarden has
)

fun generateAccentColors(
    seed: String,
    saturation: Float = DEFAULT_HUE,
): AccentColors {
    val hue = run {
        val r = FNV.fnv1_32(seed).rem(60)
        r.toFloat() * 6f // hue
    }
    return generateAccentColors(
        hue = hue,
        saturation = saturation,
    )
}

fun generateAccentColors(
    hue: Float, // 0f..360f
    saturation: Float = DEFAULT_HUE,
): AccentColors {
    val accentLight = ArgbColor.hsv(
        hue = hue,
        saturation = saturation,
        value = 0.8f,
    )
    val accentDark = ArgbColor.hsv(
        hue = hue,
        saturation = saturation,
        value = 0.8f,
    )
    return AccentColors(
        light = accentLight,
        dark = accentDark,
    )
}
