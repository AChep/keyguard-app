package com.artemchep.keyguard.feature.navigation.state

import com.artemchep.keyguard.common.model.ArgbColor

/**
 * The parts of the screen's theme that state producers read, independent
 * of the UI toolkit.
 */
data class ScreenAppearance(
    val isDark: Boolean,
    val searchHighlightBackground: ArgbColor,
    val searchHighlightContent: ArgbColor,
) {
    companion object {
        /** Matches the default Material 3 light color scheme. */
        val Light = ScreenAppearance(
            isDark = false,
            searchHighlightBackground = ArgbColor(0xFFFFD8E4.toInt()),
            searchHighlightContent = ArgbColor(0xFF31111D.toInt()),
        )

        /** Matches the default Material 3 dark color scheme. */
        val Dark = ScreenAppearance(
            isDark = true,
            searchHighlightBackground = ArgbColor(0xFF633B48.toInt()),
            searchHighlightContent = ArgbColor(0xFFFFD8E4.toInt()),
        )
    }
}
