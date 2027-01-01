@file:OptIn(ExperimentalMaterial3Api::class)

package com.artemchep.keyguard.feature.detail

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.home.vault.component.VaultItemIcon2
import com.artemchep.keyguard.feature.home.vault.component.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.component.rememberSecretAccentColor
import com.artemchep.keyguard.feature.home.vault.component.surfaceColorAtElevationSemi
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewHeaderState
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.empty_value
import com.artemchep.keyguard.res.item_not_found
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatItemLayout
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.rememberListScreenState
import com.artemchep.keyguard.ui.shimmer.shimmer
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.text.AutoSizeText
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.tooltip.Tooltip
import org.jetbrains.compose.resources.stringResource
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem as DetailRow

private const val EDIT_FOCUS_KEY = "toolbar.edit"

private const val OPTIONS_FOCUS_KEY = "toolbar.options"

/** The routes supply their own commands. Skeletons never participate in focus or saved scroll. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ItemDetailScaffold(
    header: VaultViewHeaderState,
    rows: List<DetailRow>?,
    version: DetailVersion?,
    focusFirstField: Boolean = false,
    animateRows: Boolean = false,
    useLocalAccent: Boolean = false,
    actions: @Composable RowScope.(edit: Modifier, options: Modifier) -> Unit,
    floatingAction: FabState?,
    floatingActionButton: @Composable FabScope.() -> Unit,
) {
    val listKeys = remember(rows) { rows.orEmpty().map { it.id } }
    val (listState, scrollBehavior, focus) = rememberListScreenState(
        listKeys = listKeys,
        focusFirstOnEnter = focusFirstField,
    )
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { ItemDetailTitle(header, useLocalAccent) },
                navigationIcon = { NavigationIcon() },
                actions = {
                    actions(
                        focus.target(EDIT_FOCUS_KEY, inList = false),
                        focus.target(OPTIONS_FOCUS_KEY, inList = false),
                    )
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = rememberUpdatedState(floatingAction),
        floatingActionButton = floatingActionButton,
        listModifier = focus.listModifier,
        listState = listState,
        contentFocus = focus.rememberScaffoldContentFocus(topBar = true),
    ) {
        when {
            header.isLoading -> detailSkeleton()

            rows == null -> Unit

            rows.isEmpty() -> item("header.empty") { EmptySearchView() }

            else -> detailRows(rows, version) { row ->
                val modifier = focus.target(row.id)
                VaultViewItem(
                    modifier = if (animateRows) modifier.animateItem() else modifier,
                    item = row,
                )
            }
        }
    }
}

/** Keep focus and scroll by row ID, but never restore a previous version's reveal. */
internal fun LazyListScope.detailRow(
    row: DetailRow,
    version: DetailVersion?,
    content: @Composable LazyItemScope.(DetailRow) -> Unit,
) {
    item(key = row.id, contentType = row::class) {
        key(version) { content(row) }
    }
}

internal fun LazyListScope.detailRows(
    rows: List<DetailRow>,
    version: DetailVersion?,
    content: @Composable LazyItemScope.(DetailRow) -> Unit,
) {
    items(rows, key = { it.id }, contentType = { it::class }) { row ->
        key(version) { content(row) }
    }
}

private const val SKELETON_LABEL_WIDTH = 0.15f
private const val SKELETON_VALUE_WIDTH = 0.38f
private const val SKELETON_TITLE_WIDTH = 0.33f

private fun LazyListScope.detailSkeleton() {
    repeat(2) { index ->
        item(index) {
            val contentColor = LocalContentColor.current.copy(alpha = DisabledEmphasisAlpha)
            FlatItemLayout(
                modifier = Modifier.shimmer(),
                backgroundColor = contentColor.copy(alpha = 0.08f),
                content = {
                    Box(
                        Modifier.height(13.dp).fillMaxWidth(SKELETON_LABEL_WIDTH)
                            .clip(MaterialTheme.shapes.medium)
                            .background(contentColor.copy(alpha = 0.2f)),
                    )
                    Box(
                        Modifier.padding(top = 4.dp).height(18.dp).fillMaxWidth(SKELETON_VALUE_WIDTH)
                            .clip(MaterialTheme.shapes.medium)
                            .background(contentColor),
                    )
                },
            )
        }
    }
    item(-1) {
        val contentColor = LocalContentColor.current.copy(alpha = DisabledEmphasisAlpha)
        repeat(2) {
            Box(
                modifier = Modifier.padding(top = 8.dp).fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.shimmer().height(10.dp).fillMaxWidth(SKELETON_VALUE_WIDTH)
                        .clip(MaterialTheme.shapes.medium)
                        .background(contentColor.copy(alpha = 0.23f)),
                )
            }
        }
    }
}

@Composable
private fun ItemDetailTitle(
    header: VaultViewHeaderState,
    useLocalAccent: Boolean,
) = Row(
    verticalAlignment = Alignment.CenterVertically,
) {
    ItemDetailAvatar(header, useLocalAccent)
    Spacer(modifier = Modifier.width(16.dp))
    when {
        header.isLoading -> {
            SkeletonText(
                modifier = Modifier
                    .fillMaxWidth(SKELETON_TITLE_WIDTH),
                emphasis = MediumEmphasisAlpha,
            )
        }

        header.name != null -> {
            val title = header.name
                .takeUnless { it.isEmpty() }
            Tooltip(
                valueOrNull = title,
                tooltip = { text ->
                    Text(
                        text,
                        maxLines = 8,
                    )
                },
            ) {
                if (title != null) {
                    AutoSizeText(
                        text = title,
                        maxLines = 2,
                        minTextSize = MaterialTheme.typography.titleSmall.fontSize,
                        maxTextSize = LocalTextStyle.current.fontSize,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = stringResource(Res.string.empty_value),
                        color = LocalContentColor.current
                            .combineAlpha(DisabledEmphasisAlpha),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        else -> {
            Text(
                text = stringResource(Res.string.item_not_found),
                color = MaterialTheme.colorScheme.error
                    .combineAlpha(LocalContentColor.current.alpha),
            )
        }
    }
    Spacer(modifier = Modifier.width(8.dp))
}

@Composable
private fun ItemDetailAvatar(
    header: VaultViewHeaderState,
    useLocalAccent: Boolean,
) {
    val shimmerColor = LocalContentColor.current
        .combineAlpha(DisabledEmphasisAlpha)

    val icon = header.icon
    val avatarBackground = when {
        icon == null -> shimmerColor

        (icon is VaultItemIcon.VectorIcon || icon is VaultItemIcon.TextIcon) &&
            (useLocalAccent || header.hasRemoteService) -> rememberSecretAccentColor(
            accentLight = header.accentLight,
            accentDark = header.accentDark,
        )

        else ->
            MaterialTheme.colorScheme
                .surfaceColorAtElevationSemi(elevation = LocalAbsoluteTonalElevation.current + 8.dp)
                .combineAlpha(LocalContentColor.current.alpha)
    }
    Avatar(
        modifier = Modifier
            .then(
                if (header.isLoading) {
                    Modifier
                        .shimmer()
                } else {
                    Modifier
                },
            ),
        color = avatarBackground,
    ) {
        if (icon != null) {
            VaultItemIcon2(
                icon,
                modifier = Modifier
                    .alpha(LocalContentColor.current.alpha),
            )
        }
    }
}
