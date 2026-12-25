@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.surfaceShape
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesPairCard
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_collection_new_title
import com.artemchep.keyguard.res.native_collections_empty_text
import com.artemchep.keyguard.res.native_collections_show_all
import com.artemchep.keyguard.ui.grid.gridCardContainerColor
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.tooltip.Tooltip
import org.jetbrains.compose.resources.stringResource

/** The collections of a shareable native account on its screen, as one group. */
@Composable
internal fun NativeCollectionsCard(state: NativeCollectionsCardState) {
    when (state) {
        is NativeCollectionsCardState.Content -> NativeCollectionsGroup(state)

        is NativeCollectionsCardState.Create -> KeyguardDevicesPairCard(
            modifier = Modifier
                .padding(horizontal = Dimens.contentPadding)
                .fillMaxWidth(),
            icon = Icons.Outlined.KeyguardCollection,
            shape = MaterialShapes.Cookie9Sided,
            title = stringResource(Res.string.native_collection_new_title),
            text = stringResource(Res.string.native_collections_empty_text),
            containerColor = gridCardContainerColor(),
            contentColor = MaterialTheme.colorScheme.onSurface,
            actions = emptyList(),
            onClick = state.onCreate,
        )

        is NativeCollectionsCardState.Empty -> FlatItemSimpleExpressive(
            backgroundColor = gridCardContainerColor(),
            leading = { CollectionsIcon() },
            title = { Text(state.text) },
            enabled = true,
        )
    }
}

// Each cell needs room for the name, a stack of readers and the navigation icon.
private fun collectionColumnCount(
    width: Dp,
    fontScale: Float,
): Int = if (width >= 520.dp * fontScale.coerceAtLeast(1f)) 2 else 1

@Composable
private fun NativeCollectionsGroup(state: NativeCollectionsCardState.Content) {
    val onShowAll = state.onShowAll
    Column {
        NativeCollectionsHeader(
            title = state.title,
            shapeState = ShapeState.START,
            onCreate = state.onCreate,
        )
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Dimens.contentPadding)) {
            val columns = collectionColumnCount(maxWidth, LocalDensity.current.fontScale)
            val rows = state.rows.chunked(columns)
            Column {
                rows.forEachIndexed { index, row ->
                    val last = index == rows.lastIndex && onShowAll == null
                    NativeCollectionCardRow(row, last)
                }
            }
        }
        if (onShowAll != null) {
            FlatItemSimpleExpressive(
                backgroundColor = gridCardContainerColor(),
                shapeState = ShapeState.END,
                title = {
                    Text(
                        text = stringResource(Res.string.native_collections_show_all),
                        color = MaterialTheme.colorScheme.primary,
                    )
                },
                trailing = { ChevronIcon() },
                onClick = onShowAll,
            )
        }
    }
}

@Composable
private fun NativeCollectionCardRow(
    row: List<NativeCollectionRowState>,
    last: Boolean,
) {
    val shape = surfaceShape(if (last) ShapeState.END else ShapeState.CENTER, LocalExpressive.current)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 1.dp, bottom = 2.dp)
            .height(IntrinsicSize.Min)
            .clip(shape),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        row.forEach { collection ->
            NativeCollectionItem(
                modifier = Modifier.weight(1f),
                rowModifier = Modifier.fillMaxHeight(),
                collection = collection,
                shapeState = ShapeState.CENTER,
                containerColor = gridCardContainerColor(),
                padding = PaddingValues(0.dp),
            )
        }
    }
}

@Composable
private fun NativeCollectionsHeader(
    title: String,
    shapeState: Int,
    onCreate: (() -> Unit)?,
) {
    FlatItemLayoutExpressive(
        backgroundColor = gridCardContainerColor(),
        shapeState = shapeState,
        // The button's touch target ends past its circle.
        contentPadding = if (onCreate != null) {
            PaddingValues(start = Dimens.contentPadding, end = Dimens.contentPadding - 4.dp, top = 6.dp, bottom = 6.dp)
        } else {
            null
        },
        leading = { CollectionsIcon() },
        content = {
            Text(
                modifier = Modifier
                    .semantics { heading() },
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
        },
        trailing = onCreate?.let {
            // composable
            {
                NativeCollectionsCreateButton(
                    onClick = it,
                )
            }
        },
        enabled = true,
    )
}

@Composable
private fun CollectionsIcon() {
    Icon(
        imageVector = Icons.Outlined.KeyguardCollection,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun NativeCollectionsCreateButton(onClick: () -> Unit) {
    val label = stringResource(Res.string.native_collection_new_title)
    Tooltip(
        valueOrNull = label,
        tooltip = { Text(it) },
    ) {
        FilledTonalIconButton(
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ),
            onClick = onClick,
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = label,
            )
        }
    }
}
