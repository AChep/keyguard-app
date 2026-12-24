package com.artemchep.keyguard.ui.selection

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.feature.home.vault.component.rememberSecretAccentColor
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.platform.leNavigationBars
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.empty_value
import com.artemchep.keyguard.res.selection_deselect_action
import com.artemchep.keyguard.ui.AvatarBuilder
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlatLayout
import com.artemchep.keyguard.ui.DropdownMinWidth
import com.artemchep.keyguard.ui.DropdownScope
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.scrollbar.LazyColumnScrollbar
import com.artemchep.keyguard.ui.surface.LocalBackgroundManager
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.util.HorizontalDivider
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.stringResource

// Fits a dropdown row: its content plus the row padding.
private val SelectionPopupWidth = DropdownMinWidth + 16.dp

private val SelectionPopupMaxHeight = 360.dp

@Composable
fun SelectionBar(
    title: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClear: (() -> Unit)?,
    items: (() -> ImmutableList<SelectionItem>)? = null,
    onDeselect: ((String) -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LocalBackgroundManager.current.colorHighest),
    ) {
        val navBarInsets = WindowInsets.leNavigationBars
            .only(WindowInsetsSides.Bottom)
        Row(
            modifier = Modifier
                .heightIn(min = 56.dp)
                .windowInsetsPadding(navBarInsets),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                enabled = onClear != null,
                onClick = {
                    onClear?.invoke()
                },
            ) {
                // TODO: Consider using Icons.Outlined.Deselect
                Icon(
                    Icons.Outlined.Clear,
                    null,
                )
            }
            Row(
                modifier = Modifier
                    .weight(1f),
            ) {
                SelectionItemsButton(
                    title = title,
                    items = items,
                    onDeselect = onDeselect,
                )
            }
            Spacer(
                modifier = Modifier
                    .width(16.dp),
            )
            trailing?.invoke(this)
        }
        HorizontalDivider()
    }
}

@Composable
private fun SelectionItemsButton(
    title: (@Composable RowScope.() -> Unit)?,
    items: (() -> ImmutableList<SelectionItem>)?,
    onDeselect: ((String) -> Unit)?,
) {
    var expanded by remember {
        mutableStateOf(false)
    }
    // Without a de-select callback, for example while the bar plays
    // its exit animation, the popup closes and its rows go inert.
    val enabled = items != null && onDeselect != null
    LaunchedEffect(enabled) {
        if (!enabled) expanded = false
    }
    val open = expanded && enabled
    // The builder the popup shows. It follows the selection only
    // while the popup is open, so a selection that changes during
    // the exit animation is never built.
    var shownItems by remember {
        mutableStateOf<(() -> ImmutableList<SelectionItem>)?>(null)
    }
    LaunchedEffect(open, items) {
        if (open) shownItems = items
    }
    // The popup can reopen before it finishes closing; each
    // opening starts with fresh state.
    var openCount by remember {
        mutableIntStateOf(0)
    }
    Box {
        SelectionCountButton(
            title = title,
            enabled = enabled,
            onClick = {
                if (!expanded) openCount += 1
                shownItems = items
                expanded = true
            },
        )
        KeyguardDropdownMenu(
            modifier = Modifier
                .width(SelectionPopupWidth),
            expanded = open,
            onDismissRequest = {
                expanded = false
            },
        ) {
            // The menu composes its content only while it is visible,
            // so the items are built only then: a selection may hold
            // thousands of them.
            val currentItems = shownItems
            if (currentItems != null) key(openCount) {
                val opening = openCount
                SelectionItemsList(
                    items = currentItems,
                    // The rows stay during the exit animation,
                    // but do nothing.
                    onDeselect = onDeselect
                        .takeIf { open },
                    isOpen = {
                        // Not a later opening either: input can
                        // arrive before the next frame.
                        expanded && openCount == opening
                    },
                    onClose = {
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun SelectionCountButton(
    title: (@Composable RowScope.() -> Unit)?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Button(
        enabled = enabled,
        onClick = onClick,
    ) {
        IconBox(
            main = Icons.AutoMirrored.Outlined.ViewList,
            secondary = null,
        )
        if (title != null) {
            Spacer(
                modifier = Modifier
                    .width(Dimens.buttonIconPadding),
            )
            title.invoke(this)
        }
    }
}

@Composable
private fun DropdownScope.SelectionItemsList(
    items: () -> ImmutableList<SelectionItem>,
    onDeselect: ((String) -> Unit)?,
    isOpen: () -> Boolean,
    onClose: () -> Unit,
) {
    // Hides a row as soon as it is tapped. It lives as long as
    // the popup, so a selection that lags behind the taps does
    // not bring a tapped row back.
    val deselectedKeys = remember {
        mutableStateSetOf<String>()
    }
    val allItems = remember(items) {
        // A duplicate key would crash the lazy list.
        items().distinctBy { it.key }
    }
    val visibleItems = allItems
        .filter { it.key !in deselectedKeys }
    if (visibleItems.isEmpty()) {
        // The selected items do not exist anymore.
        val currentOnClose by rememberUpdatedState(onClose)
        LaunchedEffect(Unit) {
            currentOnClose()
        }
        return
    }
    SelectionLazyColumn {
        items(
            items = visibleItems,
            key = { it.key },
        ) { item ->
            val onClick = onDeselect?.let {
                fun() {
                    // Input may arrive after the popup started to
                    // close, or before a tapped row hides.
                    if (!isOpen() || item.key in deselectedKeys) return
                    onDeselect(item.key)
                    // Count now, not at the last composition:
                    // two rows can be tapped within one frame.
                    val remaining = allItems
                        .count { it.key !in deselectedKeys }
                    if (remaining > 1) {
                        deselectedKeys += item.key
                    } else {
                        // Keep the last row while the popup
                        // plays its exit animation.
                        onClose()
                    }
                }
            }
            this@SelectionItemsList.SelectionItemRow(
                modifier = Modifier
                    .animateItem(),
                item = item,
                onClick = onClick,
            )
        }
    }
}

/**
 * A lazy column with a scrollbar that a dropdown
 * menu can host.
 */
@Composable
private fun SelectionLazyColumn(
    content: LazyListScope.() -> Unit,
) {
    val listState = rememberLazyListState()
    // The dropdown measures the intrinsic size of its content,
    // which a lazy list does not support.
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = SelectionPopupMaxHeight),
        content = {
            Box {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth(),
                    state = listState,
                    content = content,
                )
                // The scrollbar takes its height from the list,
                // so a short list gets a short popup.
                LazyColumnScrollbar(
                    modifier = Modifier
                        .matchParentSize(),
                    listState = listState,
                    contentPadding = PaddingValues(),
                ) {
                    // Overlay only.
                }
            }
        },
        measurePolicy = NoIntrinsicsMeasurePolicy,
    )
}

/**
 * Measures its only child as is, but answers intrinsic
 * size queries without asking the child.
 */
private object NoIntrinsicsMeasurePolicy : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurables.single().measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.place(0, 0)
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int = 0

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int = 0

    override fun IntrinsicMeasureScope.minIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = 0

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int = 0
}

@Composable
private fun DropdownScope.SelectionItemRow(
    modifier: Modifier = Modifier,
    item: SelectionItem,
    onClick: (() -> Unit)?,
) {
    val onClickLabel = stringResource(Res.string.selection_deselect_action)
    DropdownMenuItemFlatLayout(
        modifier = modifier
            .padding(
                horizontal = 8.dp,
                vertical = 1.dp,
            )
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                enabled = onClick != null,
                onClickLabel = onClickLabel,
                onClick = {
                    onClick?.invoke()
                },
            )
            .minimumInteractiveComponentSize(),
    ) {
        if (item.icon != null) {
            SelectionItemAvatar(
                icon = item.icon,
                accent = item.accent,
            )
            Spacer(
                modifier = Modifier
                    .width(16.dp),
            )
        }
        SelectionItemText(
            modifier = Modifier
                .weight(1f),
            title = item.title,
            text = item.text,
        )
        Spacer(
            modifier = Modifier
                .width(8.dp),
        )
        Icon(
            modifier = Modifier
                .size(18.dp),
            imageVector = Icons.Outlined.Clear,
            contentDescription = null,
            tint = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
        )
    }
}

@Composable
private fun SelectionItemAvatar(
    icon: VaultItemIcon,
    accent: AccentColors?,
) {
    val accentColor = if (accent != null) {
        rememberSecretAccentColor(
            accentLight = accent.light,
            accentDark = accent.dark,
        )
    } else {
        Color.Unspecified
    }
    AvatarBuilder(
        icon = icon,
        accent = accentColor,
        active = true,
        badge = {
            // Do nothing.
        },
    )
}

@Composable
private fun SelectionItemText(
    modifier: Modifier = Modifier,
    title: String,
    text: String?,
) {
    Column(
        modifier = modifier,
    ) {
        FlatItemTextContent(
            title = {
                // Like the vault list, show a placeholder
                // for an untitled item.
                val blank = title.isBlank()
                Text(
                    text = if (blank) stringResource(Res.string.empty_value) else title,
                    color = if (blank) {
                        LocalContentColor.current
                            .combineAlpha(DisabledEmphasisAlpha)
                    } else {
                        Color.Unspecified
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = text
                ?.takeIf { it.isNotBlank() }
                ?.let { value ->
                    // composable
                    {
                        Text(
                            text = value,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            compact = true,
        )
    }
}
