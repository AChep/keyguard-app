package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

@Composable
inline fun <T : Any> SmartBadgeList(
    modifier: Modifier = Modifier,
    items: List<T>,
    crossinline key: (T) -> Any,
    crossinline item: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) {
        return
    }

    SmartBadgeListContainer(
        modifier = modifier,
    ) {
        items.forEach {
            key(key(it)) {
                item(it)
            }
        }
    }
}

@Composable
fun SmartBadgeListContainer(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

/** A chip inside a row, for a thing that belongs to its item, such as an attachment. */
@Composable
fun SmartBadge(
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    title: String?,
    text: String?,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val updatedOnClick by rememberUpdatedState(onClick)

    val shape = MaterialTheme.shapes.small
    val backgroundModifier = if (selected) {
        val tintColor = MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(4.dp)
        Modifier
            .background(tintColor)
    } else if (updatedOnClick != null) {
        val tintColor = MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(1.dp)
        Modifier
            .background(tintColor)
    } else {
        Modifier
    }
    val borderModifier = if (!selected && updatedOnClick == null) {
        val tintColor = MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(1.dp)
        Modifier
            .border(Dp.Hairline, tintColor, shape)
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .then(borderModifier)
            .clip(shape)
            .then(backgroundModifier)
            .clickable(enabled = updatedOnClick != null) {
                updatedOnClick?.invoke()
            }
            .padding(
                start = 8.dp,
                end = 8.dp,
                top = 8.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(16.dp),
            ) {
                icon()
            }
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
        }
        Text(
            modifier = Modifier
                .widthIn(max = 128.dp)
                .alignByBaseline(),
            text = title
                ?: stringResource(Res.string.empty_value),
            color = if (title != null) {
                LocalContentColor.current
            } else {
                LocalContentColor.current
                    .combineAlpha(DisabledEmphasisAlpha)
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (text != null) {
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
            Text(
                modifier = Modifier
                    .widthIn(max = 128.dp)
                    .alignByBaseline(),
                text = text,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
