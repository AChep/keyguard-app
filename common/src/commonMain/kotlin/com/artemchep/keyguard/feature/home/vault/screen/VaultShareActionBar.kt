package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.platform.leIme
import com.artemchep.keyguard.platform.leNavigationBars
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.wizard.WizardBottomBar

@Composable
internal fun ShareActionBar(
    text: String,
    onClick: (() -> Unit)?,
    loading: Boolean = false,
    tonal: Boolean = false,
    guidance: @Composable ColumnScope.() -> Unit = {},
) {
    WizardBottomBar(
        text = text,
        onClick = onClick,
        // Keep the system navigation area on the page surface.
        modifier = Modifier
            .background(LocalSurfaceColor.current)
            .windowInsetsPadding(WindowInsets.leNavigationBars),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        loading = loading,
        tonal = tonal,
        guidance = guidance,
    )
}

/** Keep the actions visible when the timer and guidance need to scroll with the form. */
@Composable
internal fun ShareLayout(content: @Composable (compact: Boolean) -> Unit) {
    // Measure the usable height before deciding which notes can stay pinned.
    BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.leIme)) {
        content(maxHeight < 480.dp * LocalDensity.current.fontScale)
    }
}
