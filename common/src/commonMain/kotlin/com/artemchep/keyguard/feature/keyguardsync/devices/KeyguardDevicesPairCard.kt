@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.icons.ShapedIcon

/**
 * A card that adds a device to the group. A click runs [onClick] if there is one, else
 * opens a popup of the [actions], such as which of the two devices shows the code; with
 * neither, the card is disabled.
 */
@Suppress("LongParameterList") // The looks of a card.
@Composable
internal fun KeyguardDevicesPairCard(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    text: String,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    actions: List<ContextItem> = emptyList(),
    onClick: (() -> Unit)? = null,
) {
    val enabled = onClick != null || actions.isNotEmpty()
    val canExpand = onClick == null && actions.isNotEmpty()
    var expanded by remember(canExpand) { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .fillMaxSize(),
            onClick = {
                if (onClick != null) {
                    onClick()
                } else {
                    expanded = true
                }
            },
            enabled = enabled,
            shape = MaterialTheme.shapes.extraLarge,
            color = if (enabled) containerColor else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (enabled) contentColor else MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            KeyguardDevicesPairCardContent(
                icon = icon,
                title = title,
                text = text,
            )
        }
        KeyguardDropdownMenu(
            expanded = expanded && canExpand,
            onDismissRequest = {
                expanded = false
            },
        ) {
            actions.forEach { action ->
                DropdownMenuItemFlat(
                    action = action,
                )
            }
        }
    }
}

/** The icon of the card, its [title] and its [text]. */
@Composable
private fun KeyguardDevicesPairCardContent(
    icon: ImageVector,
    title: String,
    text: String,
) {
    val contentColor = LocalContentColor.current
    Column(
        modifier = Modifier
            .padding(20.dp),
    ) {
        ShapedIcon(
            icon = icon,
            shape = MaterialShapes.Cookie9Sided,
            containerColor = contentColor.copy(alpha = PAIR_CARD_ICON_ALPHA),
            contentColor = contentColor,
            size = 48.dp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private const val PAIR_CARD_ICON_ALPHA = 0.12f
