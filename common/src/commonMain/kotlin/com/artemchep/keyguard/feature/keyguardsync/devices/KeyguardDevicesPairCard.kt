package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.ShapedIcon
import com.artemchep.keyguard.ui.theme.combineAlpha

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
    shape: RoundedPolygon,
    title: String,
    text: String,
    containerColor: Color,
    contentColor: Color,
    actions: List<ContextItem>,
    onClick: (() -> Unit)? = null,
) {
    val enabled = onClick != null || actions.isNotEmpty()
    var expanded by remember { mutableStateOf(false) }
    // The popup closes for good once it has nothing to show: it does not open again by itself.
    val canExpand = onClick == null && actions.isNotEmpty()
    LaunchedEffect(canExpand) {
        if (!canExpand) expanded = false
    }
    Box(
        modifier = modifier,
    ) {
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
            color = if (enabled) containerColor else containerColor.combineAlpha(DisabledEmphasisAlpha),
            contentColor = if (enabled) contentColor else contentColor.combineAlpha(DisabledEmphasisAlpha),
        ) {
            KeyguardDevicesPairCardContent(
                icon = icon,
                shape = shape,
                title = title,
                text = text,
                contentColor = contentColor,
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
    shape: RoundedPolygon,
    title: String,
    text: String,
    contentColor: Color,
) {
    Column(
        modifier = Modifier
            .padding(20.dp),
    ) {
        ShapedIcon(
            icon = icon,
            shape = shape,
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
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
        )
    }
}

private const val PAIR_CARD_ICON_ALPHA = 0.12f
