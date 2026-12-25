package com.artemchep.keyguard.ui.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.surfaceColorAtElevationSemi
import com.artemchep.keyguard.ui.rightClickable

/**
 * The gap between the cards of a grid.
 */
val GridCardSpacing = 8.dp

/**
 * The narrowest card of an [ItemGrid]: two columns from about 410 dp.
 */
val GridCardMinCellWidth = 184.dp

@Composable
internal fun gridCardContainerColor(): Color = MaterialTheme.colorScheme.surfaceColorAtElevationSemi(1.dp)

/**
 * A card of an [ItemGrid], such as the GPG tools or the account
 * cards. The grid stretches the cards of a row to the same height,
 * so the card passes its min constraints to the [content]. A screen
 * reader reads the card as one item, and as a button only if it has
 * an [onClick].
 *
 * An unspecified [backgroundColor] is the surface of a card, and an
 * unspecified [contentColor] is the one for the background.
 */
@Composable
fun GridCard(
    modifier: Modifier = Modifier,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val finalBackgroundColor = backgroundColor
        .takeOrElse { gridCardContainerColor() }
    val finalContentColor = contentColor
        .takeOrElse { contentColorFor(finalBackgroundColor) }
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.large)
            .background(finalBackgroundColor)
            .then(
                if (onClick != null) {
                    Modifier
                        .combinedClickable(
                            role = Role.Button,
                            onLongClick = onLongClick,
                            onClick = onClick,
                        )
                } else {
                    Modifier
                        .semantics(mergeDescendants = true) {}
                },
            )
            .rightClickable(onLongClick),
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides finalContentColor,
            content = content,
        )
    }
}

/**
 * The content of a [GridCard] with an icon at the top: the [leading]
 * icon and the [trailing] status in the first row, and the [content],
 * usually a title and a text, at the bottom of the card.
 */
@Composable
fun GridCardContent(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
        ) {
            leading()
            Spacer(
                modifier = Modifier
                    .weight(1f),
            )
            trailing()
        }
        Spacer(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 12.dp),
        )
        content()
    }
}
