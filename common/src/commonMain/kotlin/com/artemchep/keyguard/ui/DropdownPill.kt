package com.artemchep.keyguard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp

/**
 * The option a row has now, where a click on the row opens a menu of them. It is outlined where
 * the option is not [filled]: nothing is chosen yet. It is dimmed where the menu is not [enabled].
 */
@Composable
internal fun DropdownPill(
    text: String,
    modifier: Modifier = Modifier,
    filled: Boolean = true,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val container = if (filled) {
        Modifier.background(colors.secondaryContainer, CircleShape)
    } else {
        Modifier.border(1.dp, colors.outlineVariant, CircleShape)
    }
    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else DisabledEmphasisAlpha)
            .then(container)
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.weight(1f, fill = false),
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSecondaryContainer,
        )
        Icon(
            modifier = Modifier
                .size(20.dp),
            imageVector = Icons.Outlined.ArrowDropDown,
            contentDescription = null,
            tint = colors.onSecondaryContainer,
        )
    }
}
