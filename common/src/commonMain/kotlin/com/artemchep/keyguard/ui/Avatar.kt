package com.artemchep.keyguard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.VaultItemIcon2
import com.artemchep.keyguard.feature.home.vault.component.surfaceColorAtElevationSemi
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.ui.theme.combineAlpha

@Composable
fun defaultAvatarColor() = LocalContentColor.current
    .copy(alpha = 0.05f * LocalContentColor.current.alpha)

@Composable
fun Avatar(
    modifier: Modifier = Modifier,
    color: Color = defaultAvatarColor(),
    shape: Shape = MaterialTheme.shapes.medium,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(shape)
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * An [Avatar] with the icon of a vault item and a [badge] in its corner. Only
 * an [active] item takes the [accent] color.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AvatarBuilder(
    modifier: Modifier = Modifier,
    icon: VaultItemIcon,
    accent: Color = Color.Unspecified,
    active: Boolean,
    badge: @Composable () -> Unit,
) = Box(
    modifier = modifier,
) {
    val avatarColor = accent
        .takeIf { color ->
            val fits = icon is VaultItemIcon.VectorIcon ||
                icon is VaultItemIcon.TextIcon
            fits && active && color.isSpecified
        }
        ?.let { color ->
            MaterialTheme.colorScheme.background
                .combineAlpha(0.25f)
                .compositeOver(
                    background = color,
                )
        }
        ?: MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(
                elevation = LocalAbsoluteTonalElevation.current + 8.dp,
            )
    Avatar(
        color = avatarColor,
    ) {
        VaultItemIcon2(
            icon = icon,
        )
    }

    val backgroundColor = if (!active) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    AvatarBadgeSurface(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .widthIn(max = 36.dp)
            .wrapContentWidth(
                align = Alignment.Start,
                unbounded = true,
            ),
        backgroundColor = backgroundColor,
        content = badge,
    )
}

@Composable
fun AvatarBadgeSurface(
    modifier: Modifier = Modifier,
    backgroundColor: Color,
    content: @Composable () -> Unit,
) {
    val contentColor = contentColorFor(backgroundColor)
    FlowRow(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(backgroundColor),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides contentColor,
        ) {
            content()
        }
    }
}

@Composable
fun AvatarBadgeIcon(
    modifier: Modifier = Modifier,
    imageVector: ImageVector,
) {
    Icon(
        modifier = modifier
            .size(16.dp)
            .padding(1.dp),
        imageVector = imageVector,
        contentDescription = null,
    )
}
