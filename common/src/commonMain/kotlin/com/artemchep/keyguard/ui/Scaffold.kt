package com.artemchep.keyguard.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandIn
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.pullrefresh.PullRefreshState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.platform.leDisplayCutout
import com.artemchep.keyguard.platform.leIme
import com.artemchep.keyguard.platform.leSystemBars
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.animation.animateFloatStateOneWayAsState
import com.artemchep.keyguard.ui.focus.ScaffoldContentFocus
import com.artemchep.keyguard.ui.focus.rememberFocusSlot
import com.artemchep.keyguard.ui.scrollbar.ColumnScrollbar
import com.artemchep.keyguard.ui.scrollbar.LazyColumnScrollbar
import com.artemchep.keyguard.ui.scrollbar.ScrollbarLabelLayer
import com.artemchep.keyguard.ui.scrollbar.ScrollbarLabelLayerState
import com.artemchep.keyguard.ui.scrollbar.ScrollbarSections
import com.artemchep.keyguard.ui.selection.SelectionBar
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimen
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.GlobalExpressive
import com.artemchep.keyguard.ui.theme.LocalDimens
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import kotlin.math.log10

val screenMaxWidth = 768.dp
val screenMaxWidthCompact = 480.dp

/**
 * A screen with a list.
 *
 * @param expressive draws the rows as cards and sets the gutters to match, if
 * the theme setting allows it.
 * @param insetList keeps the viewport between the bars so focused fields and error
 * messages scroll fully into view, even in a short window.
 * @param maxContentWidth limits the width of the items, from the start edge. The
 * list itself, its scrollbar and the area that scrolls stay full width. Pass
 * [Dp.Unspecified] for items that need the whole width, such as a grid that
 * adds columns.
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterialApi::class,
    ExperimentalLayoutApi::class,
)
@Composable
fun ScaffoldLazyColumn(
    modifier: Modifier = Modifier,
    topAppBarScrollBehavior: TopAppBarScrollBehavior,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionState: State<FabState?> = rememberUpdatedState(newValue = null),
    floatingActionButton: @Composable FabScope.() -> Unit = {},
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    pullRefreshState: PullRefreshState? = null,
    expressive: Boolean = true,
    containerColor: Color = LocalSurfaceColor.current,
    provideContentUserScrollEnabled: () -> Boolean = { true },
    contentColor: Color = contentColorFor(containerColor),
    contentWindowInsets: WindowInsets = scaffoldContentWindowInsets,
    overlay: @Composable OverlayScope.() -> Unit = {},
    listModifier: Modifier = Modifier,
    listVerticalArrangement: Arrangement.Vertical = Arrangement.Top,
    listState: LazyListState = rememberLazyListState(),
    maxContentWidth: Dp = screenMaxWidth,
    scrollbarSections: ScrollbarSections? = null,
    contentFocus: ScaffoldContentFocus? = null,
    insetList: Boolean = false,
    listContent: LazyListScope.() -> Unit,
) {
    val density = LocalDensity.current
    val translationYState = remember(density, pullRefreshState) {
        derivedStateOf {
            val progress = run {
                val p = pullRefreshState?.progress ?: 0f
                log10(p.coerceAtLeast(0f) * 10 + 1)
            }
            progress * density.density * 64
        }
    }
    val translationYAnimatedState = animateFloatStateOneWayAsState(translationYState)

    ProvideScaffoldLocalValues(
        expressive = expressive,
    ) {
        val scrollbarLabelLayer = remember { ScrollbarLabelLayerState() }
        Box(
            modifier = modifier,
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                topBar = rememberFocusSlot(contentFocus?.topBar, topBar),
                bottomBar = rememberFocusSlot(contentFocus?.bottomBar, bottomBar),
                snackbarHost = snackbarHost,
                floatingActionButton = rememberFocusSlot(contentFocus?.fabs) {
                    val expandedState = topAppBarScrollBehavior.rememberFabExpanded()
                    val scope = remember(
                        floatingActionState,
                        expandedState,
                    ) {
                        MutableFabScope(
                            state = floatingActionState,
                            expanded = expandedState,
                        )
                    }
                    floatingActionButton(scope)
                },
                floatingActionButtonPosition = floatingActionButtonPosition,
                containerColor = containerColor,
                contentColor = contentColor,
                contentWindowInsets = contentWindowInsets,
            ) { contentPadding ->
                val contentPaddingWithFab = calculatePaddingWithFab(
                    contentPadding = if (insetList) PaddingValues() else contentPadding,
                    fabState = floatingActionState,
                )
                val contentPaddingState = rememberUpdatedState(contentPaddingWithFab)
                val contentWidthLimit = remember(maxContentWidth) {
                    ListContentWidthLimit(maxContentWidth)
                }
                LazyColumnScrollbar(
                    modifier = Modifier
                        .fillMaxSize()
                        .consumeWindowInsets(contentWindowInsets),
                    contentPadding = contentPadding,
                    listState = listState,
                    sections = scrollbarSections,
                    labelLayer = scrollbarLabelLayer,
                ) {
                    LazyColumn(
                        modifier = (if (insetList) listModifier.padding(contentPadding) else listModifier)
                            .fillMaxSize()
                            .graphicsLayer {
                                translationY = translationYAnimatedState.value
                            }
                            .then(contentWidthLimit.modifier),
                        verticalArrangement = listVerticalArrangement,
                        contentPadding = contentWidthLimit.limit(contentPaddingWithFab),
                        state = listState,
                        userScrollEnabled = provideContentUserScrollEnabled(),
                    ) {
                        listContent()
                    }
                }
                val overlayScope = remember(contentPaddingState) {
                    MutableOverlayScope(
                        contentPadding = contentPaddingState,
                    )
                }
                overlay(overlayScope)
            }
            // The scaffold draws the floating action button over
            // its content: the label goes in a layer above it.
            ScrollbarLabelLayer(
                state = scrollbarLabelLayer,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/**
 * A screen with fixed content, at most [screenMaxWidth] wide.
 *
 * @param expressive draws the rows as cards and sets the gutters to match, if
 * the theme setting allows it.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ScaffoldColumn(
    modifier: Modifier = Modifier,
    topAppBarScrollBehavior: TopAppBarScrollBehavior,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionState: State<FabState?> = rememberUpdatedState(newValue = null),
    floatingActionButton: @Composable FabScope.() -> Unit = {},
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    expressive: Boolean = true,
    containerColor: Color = LocalSurfaceColor.current,
    provideContentUserScrollEnabled: () -> Boolean = { true },
    contentColor: Color = contentColorFor(containerColor),
    contentWindowInsets: WindowInsets = scaffoldContentWindowInsets,
    overlay: @Composable OverlayScope.() -> Unit = {},
    columnModifier: Modifier = Modifier,
    columnVerticalArrangement: Arrangement.Vertical = Arrangement.Top,
    columnHorizontalAlignment: Alignment.Horizontal = Alignment.Start,
    columnScrollState: ScrollState = rememberScrollState(),
    contentFocus: ScaffoldContentFocus? = null,
    columnContent: @Composable ColumnScope.() -> Unit,
) {
    ProvideScaffoldLocalValues(
        expressive = expressive,
    ) {
        Scaffold(
            modifier = modifier,
            topBar = rememberFocusSlot(contentFocus?.topBar, topBar),
            bottomBar = rememberFocusSlot(contentFocus?.bottomBar, bottomBar),
            snackbarHost = snackbarHost,
            floatingActionButton = rememberFocusSlot(contentFocus?.fabs) {
                val expandedState = topAppBarScrollBehavior.rememberFabExpanded()
                val scope = remember(
                    floatingActionState,
                    expandedState,
                ) {
                    MutableFabScope(
                        state = floatingActionState,
                        expanded = expandedState,
                    )
                }
                floatingActionButton(scope)
            },
            floatingActionButtonPosition = floatingActionButtonPosition,
            containerColor = containerColor,
            contentColor = contentColor,
            contentWindowInsets = contentWindowInsets,
        ) { contentPadding ->
            val contentPaddingWithFab = calculatePaddingWithFab(
                contentPadding = contentPadding,
                fabState = floatingActionState,
            )
            val contentPaddingState = rememberUpdatedState(contentPaddingWithFab)
            ColumnScrollbar(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(contentWindowInsets),
                state = columnScrollState,
                contentPadding = contentPadding,
            ) {
                Box(
                    modifier = columnModifier
                        .fillMaxSize()
                        .verticalScroll(columnScrollState, enabled = provideContentUserScrollEnabled())
                        .padding(contentPaddingWithFab),
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = screenMaxWidth),
                        verticalArrangement = columnVerticalArrangement,
                        horizontalAlignment = columnHorizontalAlignment,
                    ) {
                        columnContent()
                    }
                }
            }
            val overlayScope = remember(contentPaddingState) {
                MutableOverlayScope(
                    contentPadding = contentPaddingState,
                )
            }
            overlay(overlayScope)
        }
    }
}

@Composable
fun ProvideScaffoldLocalValues(
    expressive: Boolean,
    content: @Composable () -> Unit,
) {
    val expressive = expressive && GlobalExpressive.current
    val dimens = calculateDimens(
        expressive = expressive,
    )
    CompositionLocalProvider(
        LocalDimens provides dimens,
        LocalExpressive provides expressive,
        content = content,
    )
}

@Composable
private fun calculateDimens(
    expressive: Boolean = LocalExpressive.current,
): Dimen {
    val dimens = remember(expressive) {
        val surfaceHorizontalPadding: Dp
        val contentHorizontalPadding: Dp
        if (expressive) {
            surfaceHorizontalPadding = 16.dp
            contentHorizontalPadding = 24.dp
        } else {
            surfaceHorizontalPadding = 8.dp
            contentHorizontalPadding = 16.dp
        }
        Dimen.normal().copy(
            contentPadding = surfaceHorizontalPadding,
            textHorizontalPadding = contentHorizontalPadding,
        )
    }
    return dimens
}

@Composable
private fun calculatePaddingWithFab(
    contentPadding: PaddingValues,
    fabState: State<FabState?>,
) = run {
    val dimens = LocalDimens.current
    val screenPaddingTop = dimens.contentPadding
    val screenPaddingBottom = dimens.contentPadding
    val fabHeight = 56.dp
    val fabPadding = fabHeight + 16.dp * 2
    val extraPadding = if (fabState.value != null) {
        PaddingValues(
            top = screenPaddingTop,
            bottom = fabPadding,
        )
    } else {
        PaddingValues(
            top = screenPaddingTop,
            bottom = screenPaddingBottom,
        )
    }
    contentPadding.plus(extraPadding)
}

@Immutable
data class FabState(
    val onClick: (() -> Unit)?,
    val model: Any?,
)

@Stable
interface FabScope {
    val state: State<FabState?>

    val expanded: State<Boolean>
}

class MutableFabScope(
    override val state: State<FabState?>,
    override val expanded: State<Boolean>,
) : FabScope

@Composable
fun FabScope.DefaultFab(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = contentColorFor(color),
    icon: @Composable () -> Unit,
    text: @Composable () -> Unit,
) {
    val latestFabState = state.value
    val latestOnClick by rememberUpdatedState(latestFabState?.onClick)
    val motionScheme = MaterialTheme.motionScheme
    ExpandedIfNotEmpty(
        valueOrNull = latestFabState,
        enter = fadeIn(
            animationSpec = motionScheme.fastEffectsSpec(),
        ) + scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
        ),
        exit = scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
        ) + fadeOut(
            animationSpec = motionScheme.fastEffectsSpec(),
        ),
    ) { fabState ->
        val enabled = fabState.onClick != null
        val containerColorTarget =
            if (enabled) {
                color
            } else {
                color
                    .combineAlpha(DisabledEmphasisAlpha)
                    .compositeOver(MaterialTheme.colorScheme.surfaceVariant)
            }
        val containerColor by animateColorAsState(
            targetValue = containerColorTarget,
            animationSpec = motionScheme.fastEffectsSpec(),
            label = "FabContainerColor",
        )
        val contentColorTarget =
            if (enabled) {
                contentColor
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
                    .combineAlpha(DisabledEmphasisAlpha)
            }
        val contentColor by animateColorAsState(
            targetValue = contentColorTarget,
            animationSpec = motionScheme.fastEffectsSpec(),
            label = "FabContentColor",
        )
        ExtendedFloatingActionButton(
            modifier = modifier,
            expanded = expanded.value && enabled,
            icon = icon,
            text = text,
            containerColor = containerColor,
            contentColor = contentColor,
            onClick = {
                latestOnClick?.invoke()
            },
        )
    }
}

@Composable
fun FabScope.SmallFab(
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    onClick: (() -> Unit)?,
) {
    val latestFabState = state.value
    val latestOnClick by rememberUpdatedState(onClick)
    val motionScheme = MaterialTheme.motionScheme
    ExpandedIfNotEmpty(
        valueOrNull = latestFabState,
        enter = fadeIn(
            animationSpec = motionScheme.fastEffectsSpec(),
        ) + scaleIn(
            animationSpec = motionScheme.fastSpatialSpec(),
        ),
        exit = scaleOut(
            animationSpec = motionScheme.fastSpatialSpec(),
        ) + fadeOut(
            animationSpec = motionScheme.fastEffectsSpec(),
        ),
    ) { fabState ->
        val enabled = fabState.onClick != null
        val containerColorTarget =
            if (enabled) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
                    .combineAlpha(DisabledEmphasisAlpha)
                    .compositeOver(MaterialTheme.colorScheme.surfaceVariant)
            }
        val containerColor by animateColorAsState(
            targetValue = containerColorTarget,
            animationSpec = motionScheme.fastEffectsSpec(),
            label = "SmallFabContainerColor",
        )
        val contentColorTarget =
            if (enabled) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
                    .combineAlpha(DisabledEmphasisAlpha)
            }
        val contentColor by animateColorAsState(
            targetValue = contentColorTarget,
            animationSpec = motionScheme.fastEffectsSpec(),
            label = "SmallFabContentColor",
        )
        SmallFloatingActionButton(
            modifier = modifier,
            containerColor = containerColor,
            contentColor = contentColor,
            onClick = {
                latestOnClick?.invoke()
            },
        ) {
            icon()
        }
    }
}

@Composable
fun DefaultSelection(
    state: Selection?,
) {
    ExpandedIfNotEmpty(
        valueOrNull = state,
    ) { selection ->
        SelectionBar(
            title = {
                val text = stringResource(Res.string.selection_n_selected, selection.count)
                Text(
                    text = text,
                    maxLines = 2,
                )
            },
            trailing = {
                val updatedOnSelectAll by rememberUpdatedState(selection.onSelectAll)
                IconButton(
                    enabled = updatedOnSelectAll != null,
                    onClick = {
                        updatedOnSelectAll?.invoke()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SelectAll,
                        contentDescription = null,
                    )
                }

                OptionsButton(
                    actions = selection.actions,
                )
            },
            onClear = selection.onClear,
            items = selection.items,
            // The bar keeps the last selection while it animates
            // out; the popup must not act on it.
            onDeselect = selection.onDeselect
                .takeIf { state != null },
        )
    }
}

@Stable
interface OverlayScope {
    val contentPadding: State<PaddingValues>
}

internal class MutableOverlayScope(
    override val contentPadding: State<PaddingValues>,
) : OverlayScope

@Composable
fun OverlayScope.DefaultProgressBar(
    modifier: Modifier = Modifier,
    visible: Boolean,
) {
    val topPadding = Dimens.contentPadding
    val contentPadding = contentPadding
    val finalPadding = remember(topPadding, contentPadding) {
        derivedStateOf {
            val p = PaddingValues(top = topPadding)
            contentPadding.value - p
        }
    }
    AnimatedVisibility(
        modifier = modifier
            .padding(finalPadding.value),
        visible = visible,
        enter = fadeIn() + expandIn(
            initialSize = {
                IntSize(it.width, 0)
            },
        ),
        exit = shrinkOut(
            targetSize = {
                IntSize(it.width, 0)
            },
        ) + fadeOut(),
    ) {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth(),
        )
    }
}

@Immutable
data class Selection(
    val count: Int,
    val actions: ImmutableList<ContextItem>,
    val onSelectAll: (() -> Unit)? = null,
    val onClear: (() -> Unit)? = null,
    /** Item identities captured by these actions, when the producer exposes them. */
    val selectedIds: ImmutableSet<String> = persistentSetOf(),
    /**
     * Builds the selected items for the selection popup. Called
     * only while the popup is open.
     */
    val items: (() -> ImmutableList<SelectionItem>)? = null,
    /** Deselects the item with the given [SelectionItem.key]. */
    val onDeselect: ((String) -> Unit)? = null,
)

val scaffoldContentWindowInsets
    @Composable
    get() = WindowInsets.leSystemBars
        .union(WindowInsets.leDisplayCutout)
        .union(WindowInsets.leIme)
