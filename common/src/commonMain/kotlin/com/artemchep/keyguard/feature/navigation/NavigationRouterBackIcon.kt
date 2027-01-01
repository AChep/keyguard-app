package com.artemchep.keyguard.feature.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.back
import com.artemchep.keyguard.ui.surface.LocalSurfaceElevation
import com.artemchep.keyguard.ui.surface.surfaceNextGroupColorToElevationColor
import com.artemchep.keyguard.ui.theme.LocalExpressive
import org.jetbrains.compose.resources.stringResource

@Composable
fun NavigationIcon(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    val visualStack = LocalNavigationNodeVisualStack.current
    val backVisible = visualStack.size > 1
    if (backVisible) {
        val navigationId by rememberUpdatedState(visualStack.last().id)
        val controller by rememberUpdatedState(LocalNavigationController.current)

        NavigationBackButton(
            modifier = modifier,
            onBack = onBack ?: {
                val intent = NavigationIntent.PopById(navigationId, exclusive = false)
                controller.queue(intent)
            },
        )
    }
}

/** A step handles Back itself even when there is no parent route. */
@Composable
internal fun NavigationBackButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onBack: () -> Unit,
) {
    val containerColor = if (LocalExpressive.current) {
        surfaceNextGroupColorToElevationColor(LocalSurfaceElevation.current.to)
    } else {
        Color.Unspecified
    }
    IconButton(
        modifier = modifier,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = containerColor,
            disabledContainerColor = containerColor,
        ),
        onClick = onBack,
    ) {
        Icon(
            Icons.AutoMirrored.Outlined.ArrowBack,
            contentDescription = stringResource(Res.string.back),
        )
    }
}
