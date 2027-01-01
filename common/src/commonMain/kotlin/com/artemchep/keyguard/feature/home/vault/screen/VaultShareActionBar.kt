package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.screenMaxWidthCompact
import com.artemchep.keyguard.ui.wizard.WizardBottomBar
import com.artemchep.keyguard.ui.wizard.WizardSecondaryButton
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ShareActionBar(
    text: String,
    onClick: (() -> Unit)?,
    loading: Boolean = false,
    tonal: Boolean = false,
    destructive: Boolean = false,
    wide: Boolean = false,
    icon: ImageVector? = null,
    secondary: ShareAction? = null,
    guidance: @Composable ColumnScope.() -> Unit = {},
) {
    WizardBottomBar(
        text = text,
        onClick = onClick,
        loading = loading,
        tonal = tonal,
        icon = icon,
        maxContentWidth = if (wide) screenMaxWidth else screenMaxWidthCompact,
        colors = if (destructive) {
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
        } else {
            null
        },
        secondaryAction = if (secondary != null) {
            { modifier ->
                WizardSecondaryButton(stringResource(secondary.label), secondary.onClick, modifier)
            }
        } else {
            null
        },
        guidance = guidance,
    )
}
