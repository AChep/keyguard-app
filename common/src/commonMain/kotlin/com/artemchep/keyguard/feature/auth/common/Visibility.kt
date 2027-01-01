package com.artemchep.keyguard.feature.auth.common

import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import arrow.core.partially1
import com.artemchep.keyguard.ui.icons.VisibilityIcon

internal val LocalMaskOnFocusLoss = staticCompositionLocalOf { false }

@Composable
fun VisibilityToggle(
    visibilityState: VisibilityState,
) {
    if (LocalMaskOnFocusLoss.current) {
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(visibilityState, focused) {
            if (!focused) visibilityState.isVisible = false
        }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { visibilityState.isVisible = false }
    }
    VisibilityToggle(
        visible = visibilityState.isVisible,
        enabled = visibilityState.isEnabled,
        onVisibleChange = { shouldBeVisible ->
            // Apply the visibility state only if the
            // button is enabled.
            if (visibilityState.isEnabled) {
                visibilityState.isVisible = shouldBeVisible
            }
        },
    )
}

@Composable
fun VisibilityToggle(
    modifier: Modifier = Modifier,
    visible: Boolean,
    enabled: Boolean = true,
    onVisibleChange: (Boolean) -> Unit,
) {
    IconButton(
        modifier = modifier,
        enabled = enabled,
        onClick = onVisibleChange.partially1(!visible),
    ) {
        VisibilityIcon(
            visible = visible,
        )
    }
}

class VisibilityState(
    isVisible: Boolean = false,
    isEnabled: Boolean = true,
) {
    var isVisible by mutableStateOf(isVisible)
    var isEnabled by mutableStateOf(isEnabled)
}
