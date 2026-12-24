package com.artemchep.keyguard.feature.apppicker

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.surfaceColorAtElevation
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.search.list.SearchListScaffold
import com.artemchep.keyguard.feature.search.sort.SortButton
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import org.jetbrains.compose.resources.stringResource

@Composable
fun AppPickerScreen(
    transmitter: RouteResultTransmitter<AppPickerResult>,
) {
    val loadableState = produceAppPickerState(
        transmitter = transmitter,
    )
    AppPickerScreen(
        loadableState = loadableState,
    )
}

@Composable
fun AppPickerScreen(
    loadableState: Loadable<AppPickerState>,
) {
    val state = loadableState.getOrNull()
    SearchListScaffold(
        loadableState = loadableState,
        title = stringResource(Res.string.apppicker_header_title),
        searchPlaceholder = stringResource(Res.string.apppicker_search_placeholder),
        errorText = "Failed to load app list!",
        itemKey = { it.key },
        toolbarActions = {
            if (state != null) {
                val sort by state.sort.collectAsState()
                AppPickerSortButton(
                    state = sort,
                )
            }
        },
        skeleton = {
            skeletonItems()
        },
        noItems = {
            NoItemsPlaceholder()
        },
    ) { item ->
        AppItem(
            modifier = Modifier.animateItem(),
            item = item,
        )
    }
}

@Composable
private fun AppPickerSortButton(
    modifier: Modifier = Modifier,
    state: AppPickerState.Sort,
) {
    val filters = state.sort
    val clearFilters = state.clearSort
    SortButton(
        modifier = modifier,
        items = filters,
        onClear = clearFilters,
    )
}

@Composable
private fun NoItemsPlaceholder() {
    EmptySearchView(
        text = {
            Text(
                text = stringResource(Res.string.apppicker_empty_label),
            )
        },
    )
}

@Composable
private fun AppItem(
    modifier: Modifier,
    item: AppPickerState.Item,
) {
    FlatItemSimpleExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        leading = {
            FaviconIcon(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape),
                imageModel = {
                    item.icon
                },
            )
        },
        title = {
            Text(item.name)
        },
        text = {
            Text(item.text)
        },
        trailing = {
            if (item.system) {
                val elevation = LocalAbsoluteTonalElevation.current
                Text(
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme
                                .surfaceColorAtElevation(elevation + 2.dp),
                            MaterialTheme.shapes.small,
                        )
                        .padding(
                            horizontal = 6.dp,
                            vertical = 2.dp,
                        ),
                    text = stringResource(Res.string.apppicker_system_app_label),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        },
        onClick = item.onClick,
    )
}
