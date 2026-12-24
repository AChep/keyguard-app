package com.artemchep.keyguard.feature.filter.list

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.filter.view.CipherFilterViewFullRoute
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.navigation.navigationNextEntryOrNull
import com.artemchep.keyguard.feature.search.list.SearchListScaffold
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasDynamicShortcuts
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AvatarBuilder
import com.artemchep.keyguard.ui.DefaultSelection
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.defaultAvatarColor
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.selectedContainer
import org.jetbrains.compose.resources.stringResource

@Composable
fun CipherFiltersListScreen(
) {
    val loadableState = produceCipherFiltersListState()
    CipherFiltersListScreen(
        loadableState = loadableState,
    )
}

@Composable
fun CipherFiltersListScreen(
    loadableState: Loadable<CipherFiltersListState>,
) {
    SearchListScaffold(
        loadableState = loadableState,
        title = stringResource(Res.string.customfilters_header_title),
        searchPlaceholder = stringResource(Res.string.customfilters_search_placeholder),
        errorText = "Failed to load filters list!",
        itemKey = { it.key },
        bottomBar = {
            when (loadableState) {
                is Loadable.Ok -> {
                    val selectionOrNull by loadableState.value.selection.collectAsState()
                    DefaultSelection(
                        state = selectionOrNull,
                    )
                }
                is Loadable.Loading -> {
                    // Do nothing
                }
            }
        },
        skeleton = {
            skeletonItems(
                avatar = SkeletonItemAvatar.LARGE,
            )
        },
        noItems = {
            EmptySearchView()
        },
        footer = {
            if (CurrentPlatform.hasDynamicShortcuts()) {
                item("note") {
                    DynamicShortcutsNote()
                }
            }
        },
    ) { item ->
        FilterItem(
            modifier = Modifier.animateItem(),
            item = item,
        )
    }
}

@Composable
private fun DynamicShortcutsNote() {
    Spacer(
        modifier = Modifier
            .height(32.dp),
    )
    Icon(
        modifier = Modifier
            .padding(horizontal = Dimens.horizontalPadding),
        imageVector = Icons.Outlined.Info,
        contentDescription = null,
        tint = LocalContentColor.current.combineAlpha(alpha = MediumEmphasisAlpha),
    )
    Spacer(
        modifier = Modifier
            .height(16.dp),
    )
    Text(
        modifier = Modifier
            .padding(horizontal = Dimens.horizontalPadding),
        text = stringResource(Res.string.customfilters_dynamic_shortcut_tip),
        style = MaterialTheme.typography.bodyMedium,
        color = LocalContentColor.current
            .combineAlpha(alpha = MediumEmphasisAlpha),
    )
}

@Composable
private fun FilterItem(
    modifier: Modifier,
    item: CipherFiltersListState.Item,
) {
    val selectableState by item.selectableState.collectAsState()

    val onClick = selectableState.onClick
    // fallback to default
        ?: item.onClick
            .takeIf { selectableState.can }
    val onLongClick = selectableState.onLongClick

    val backgroundColor = when {
        selectableState.selected -> MaterialTheme.colorScheme.primaryContainer
        else -> run {
            if (LocalHasDetailPane.current) {
                val nextEntry = navigationNextEntryOrNull()
                val nextRoute = nextEntry?.route as? CipherFilterViewFullRoute

                val selected = nextRoute?.args?.model?.id == item.key
                if (selected) {
                    return@run MaterialTheme.colorScheme.selectedContainer
                }
            }

            Color.Unspecified
        }
    }
    FlatItemSimpleExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        backgroundColor = backgroundColor,
        leading = {
            AvatarBuilder(
                icon = item.icon,
                accent = defaultAvatarColor(),
                active = true,
                badge = {
                    // Do nothing.
                },
            )
        },
        title = {
            Text(item.name)
        },
        trailing = {
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )

            val checkbox = when {
                selectableState.selecting -> true
                else -> false
            }
            Crossfade(
                modifier = Modifier
                    .size(
                        width = 36.dp,
                        height = 36.dp,
                    ),
                targetState = checkbox,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (it) {
                        Checkbox(
                            checked = selectableState.selected,
                            onCheckedChange = null,
                        )
                    } else {
                        ChevronIcon()
                    }
                }
            }
        },
        onClick = onClick,
        onLongClick = onLongClick,
    )
}
