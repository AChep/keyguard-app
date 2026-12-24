package com.artemchep.keyguard.feature.entryicon

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.dialog.Dialog
import com.artemchep.keyguard.feature.dialog.dialogTabTargets
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.focus.arrowKeyFocusNavigation
import com.artemchep.keyguard.ui.icons.EntryIconCategory
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.icons.presentation
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.GlobalExpressive
import com.artemchep.keyguard.ui.tooltip.Tooltip
import com.artemchep.keyguard.ui.util.HorizontalDivider
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun EntryIconPickerScreen(
    route: EntryIconPickerRoute,
    transmitter: RouteResultTransmitter<EntryIconResult>,
) {
    val state = produceEntryIconPickerState(route, transmitter) ?: return
    EntryIconPickerDialog(state)
}

@Composable
internal fun EntryIconPickerDialog(state: EntryIconPickerState) {
    val cancel = remember { FocusRequester() }
    Dialog(
        icon = icon(state.selected.presentation().vector()),
        title = { Text(stringResource(Res.string.entry_icon_choose)) },
        contentScrollable = false,
        content = { IconChoices(state, cancel) },
        actions = {
            TextButton(modifier = Modifier.focusRequester(cancel), onClick = state.onDismiss) {
                Text(stringResource(Res.string.cancel))
            }
            TextButton(onClick = state.onChooseImage) {
                Text(stringResource(Res.string.entry_icon_choose_image))
            }
        },
    )
}

// Each heading occupies one grid item. Start at the heading so the selection has context.
private fun categoryIndex(icon: KeePassIcon): Int {
    if (icon == KeePassIcon.Key) return 0
    return EntryIconCategory.entries.takeWhile { icon !in it.icons }.sumOf { 1 + it.icons.size }
}

@Composable
private fun rememberIconGrid(
    state: EntryIconPickerState,
    automatic: FocusRequester,
    selected: FocusRequester,
): LazyGridState {
    val icon = state.selected
    val imageIndex = state.images.indexOf(state.image)
    val imageRows = if (state.images.isEmpty()) 0 else state.images.size + 1
    val heading = if (imageIndex >= 0 || icon == KeePassIcon.Key) 0 else categoryIndex(icon) + imageRows
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = heading)
    LaunchedEffect(icon, imageIndex) {
        if (imageIndex < 0 && icon == KeePassIcon.Key) {
            automatic.requestFocus()
            return@LaunchedEffect
        }
        val index = if (imageIndex >= 0) {
            imageIndex + 1
        } else {
            val group = EntryIconCategory.entries.first { icon in it.icons }
            heading + 1 + group.icons.indexOf(icon)
        }
        val layout = snapshotFlow { grid.layoutInfo }.first { it.totalItemsCount > 0 }
        val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
        if (item == null || item.offset.y + item.size.height > layout.viewportEndOffset) {
            grid.requestScrollToItem(index)
            snapshotFlow { grid.layoutInfo.visibleItemsInfo }.first { items -> items.any { it.index == index } }
        }
        selected.requestFocus()
    }
    return grid
}

@Composable
private fun IconChoices(state: EntryIconPickerState, cancel: FocusRequester) {
    val automatic = remember { FocusRequester() }
    val selected = remember { FocusRequester() }
    val grid = rememberIconGrid(state, automatic, selected)
    Column(
        modifier = Modifier
            .selectableGroup()
            .arrowKeyFocusNavigation(),
    ) {
        IconChoice(
            icon = KeePassIcon.Key,
            label = stringResource(Res.string.entry_icon_automatic),
            state = state,
            modifier = Modifier
                .padding(horizontal = Dimens.horizontalPadding)
                .padding(bottom = 8.dp)
                .focusRequester(automatic),
        )
        Box {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(48.dp),
                state = grid,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 424.dp)
                    .dialogTabTargets(previous = automatic, next = cancel),
                contentPadding = PaddingValues(horizontal = Dimens.horizontalPadding, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                imageChoices(state, selected)
                predefinedChoices(state, selected)
            }
            if (grid.canScrollBackward) {
                HorizontalDivider(Modifier.align(Alignment.TopCenter), transparency = false)
            }
            if (grid.canScrollForward) {
                HorizontalDivider(Modifier.align(Alignment.BottomCenter), transparency = false)
            }
        }
    }
}

private fun LazyGridScope.predefinedChoices(state: EntryIconPickerState, selected: FocusRequester) {
    EntryIconCategory.entries.forEach { category ->
        item(key = category.name, span = { GridItemSpan(maxLineSpan) }) {
            Section(
                modifier = Modifier.semantics { heading() },
                text = stringResource(category.label),
            )
        }
        items(category.icons, key = { it.name }) { icon ->
            val label = stringResource(icon.presentation().label)
            val focus = if (icon == state.selected && state.image?.png == null) {
                Modifier.focusRequester(selected)
            } else Modifier
            IconTooltip(label) {
                IconChoice(icon = icon, label = label, state = state, modifier = focus)
            }
        }
    }
}

private fun LazyGridScope.imageChoices(state: EntryIconPickerState, selected: FocusRequester) {
    if (state.images.isNotEmpty()) {
        item(key = "images", span = { GridItemSpan(maxLineSpan) }) {
            Section(
                modifier = Modifier.semantics { heading() },
                text = stringResource(Res.string.entry_icon_images),
            )
        }
        itemsIndexed(state.images) { index, image ->
            IconChoice(
                icon = KeePassIcon.Key,
                label = stringResource(Res.string.entry_icon_image, index + 1),
                state = state,
                modifier = if (image == state.image) Modifier.focusRequester(selected) else Modifier,
                image = image,
            )
        }
    }
}

@Composable
private fun IconChoice(
    icon: KeePassIcon,
    label: String,
    state: EntryIconPickerState,
    modifier: Modifier,
    image: EntryImage? = null,
) {
    val automatic = image == null && icon == KeePassIcon.Key
    val selected = if (image == null) state.image?.png == null && icon == state.selected else image == state.image
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val shape = choiceShape(interactions, selected || automatic)
    val background = when {
        selected -> colors.primaryContainer
        hovered -> colors.secondaryContainer
        automatic -> colors.surfaceContainerHighest
        else -> Color.Transparent
    }
    val tint = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .fillMaxWidth()
            .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
            .clip(shape)
            .background(background)
            .selectable(
                selected = selected,
                interactionSource = interactions,
                indication = ripple(),
                role = Role.RadioButton,
                onClick = { if (image == null) state.onSelect(icon) else state.onSelectImage(image) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (image?.png != null) {
            EntryImageView(image.png, modifier = Modifier.size(32.dp).clip(CircleShape), label = label)
        } else if (automatic) {
            Row(
                modifier = Modifier.padding(horizontal = Dimens.horizontalPadding, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon.presentation().vector(), contentDescription = null, tint = tint)
                Text(label, style = MaterialTheme.typography.labelLarge, color = tint)
            }
        } else {
            Icon(icon.presentation().vector(), contentDescription = label, tint = tint)
        }
    }
}

@Composable
private fun choiceShape(interactions: MutableInteractionSource, rounded: Boolean): RoundedCornerShape {
    val pressed by interactions.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = when {
            pressed && GlobalExpressive.current -> 8.dp
            rounded -> 16.dp
            else -> 24.dp
        },
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    )
    return RoundedCornerShape(corner)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IconTooltip(label: String, content: @Composable () -> Unit) {
    if (CurrentPlatform is Platform.Desktop) {
        Tooltip(valueOrNull = label, tooltip = { Text(it) }, content = content)
    } else {
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text(label) } },
            state = rememberTooltipState(),
            content = content,
        )
    }
}
