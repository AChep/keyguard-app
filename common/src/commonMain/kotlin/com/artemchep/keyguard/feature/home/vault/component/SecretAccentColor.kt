package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.toColor

/** The accent of an account or an item that is readable on the current content color. */
@Composable
fun rememberSecretAccentColor(
    accentLight: Color,
    accentDark: Color,
): Color {
    val color = LocalContentColor.current
    val accent = if (color.luminance() > 0.5f) accentDark else accentLight
    return accent.combineAlpha(alpha = color.alpha)
}

@Composable
fun rememberSecretAccentColor(
    accentLight: ArgbColor,
    accentDark: ArgbColor,
): Color = rememberSecretAccentColor(
    accentLight = accentLight.toColor(),
    accentDark = accentDark.toColor(),
)
