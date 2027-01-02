package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemsNote
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.navigation.LocalNavigationNodeVisualStack
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAlternative
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflict
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewPayload
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.hide
import com.artemchep.keyguard.res.native_conflicts_after_sync
import com.artemchep.keyguard.res.native_conflicts_empty
import com.artemchep.keyguard.res.native_conflicts_help
import com.artemchep.keyguard.res.native_conflicts_incomplete
import com.artemchep.keyguard.res.native_conflicts_read_only
import com.artemchep.keyguard.res.native_conflicts_saved
import com.artemchep.keyguard.res.native_conflicts_show
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.res.native_conflicts_use
import com.artemchep.keyguard.res.native_excluded_empty
import com.artemchep.keyguard.res.native_excluded_help
import com.artemchep.keyguard.res.native_excluded_item
import com.artemchep.keyguard.res.native_excluded_show
import com.artemchep.keyguard.res.native_excluded_title
import com.artemchep.keyguard.res.native_item_reopen_text
import com.artemchep.keyguard.res.native_sync_guidance
import com.artemchep.keyguard.res.native_sync_guidance_own
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.res.syncstatus_status_failed
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeReviewScreen(route: NativeReviewRoute) {
    val title = when (route) {
        is NativeReviewRoute.Item -> Res.string.native_conflicts_title
        is NativeReviewRoute.Copy -> Res.string.native_excluded_title
    }
    NativeReviewContent(produceNativeReviewState(route), title)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeReviewContent(
    state: NativeReviewState,
    title: StringResource,
) {
    // The dialog outlives the lazy row, but never the snapshot that was reviewed.
    var choice by remember(state) { mutableStateOf<NativeReviewChoice?>(null) }
    val scroll = ToolbarBehavior.behavior()
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val review = state as? NativeReviewState.Conflicts
    // At the root of the detail pane the adjacent list already names this screen.
    val paneTitle = review?.title?.takeIf { LocalNavigationNodeVisualStack.current.size == 1 }
    val next = review?.savedAt?.coerceAtMost(review.fields.lastIndex)?.takeIf { it >= 0 }
    if (review != null && next != null) {
        LaunchedEffect(review.fields, next) {
            // The introduction above the fields can fill a compact window at large font sizes.
            val row = next + 1
            if (list.layoutInfo.visibleItemsInfo.none { it.index == row }) list.scrollToItem(row)
            snapshotFlow { list.layoutInfo.visibleItemsInfo.any { it.index == row } }.first { it }
            focus.requestFocus()
        }
    }
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scroll,
        listState = list,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = paneTitle ?: stringResource(title),
                        style = LocalTextStyle.current.withContentDirection(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scroll,
            )
        },
    ) {
        reviewBody(state, paneTitle == null, focus, next) { choice = it }
    }
    val pending = choice ?: return
    if (state is NativeReviewState.Conflicts && state.resolve != null) {
        ReviewConfirmation(pending, state, onDismiss = { choice = null })
    }
}

private fun LazyListScope.reviewBody(
    state: NativeReviewState,
    showTitle: Boolean,
    focus: FocusRequester,
    next: Int?,
    onChoose: (NativeReviewChoice) -> Unit,
) {
    when (state) {
        NativeReviewState.Loading -> item { SkeletonItem() }

        NativeReviewState.Syncing -> item {
            NativeItemsNote(Res.string.syncstatus_status_syncing)
        }

        NativeReviewState.Saved -> item {
            NativeItemsNote(Res.string.native_conflicts_saved, type = SimpleNote.Type.OK, announce = true)
        }

        NativeReviewState.Unavailable -> item {
            NativeItemsNote(Res.string.native_item_reopen_text)
        }

        is NativeReviewState.Failed -> item { ReviewFailure(state) }

        is NativeReviewState.Conflicts -> {
            item { ConflictIntro(state, showTitle = showTitle) }
            itemsIndexed(state.fields, key = { _, field -> field.view.toString() + field.path }) { index, field ->
                Conflict(field, state, focus.takeIf { index == next }) { onChoose(NativeReviewChoice(field, it)) }
            }
        }

        is NativeReviewState.Excluded -> {
            item {
                Intro(state.changes.isEmpty(), Res.string.native_excluded_empty, Res.string.native_excluded_help)
            }
            excludedChanges(state)
        }
    }
}

@Composable
private fun ConflictIntro(
    state: NativeReviewState.Conflicts,
    showTitle: Boolean,
) {
    state.title?.takeIf { showTitle }?.let { title ->
        Text(
            text = title,
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp)
                .semantics { heading() },
            style = MaterialTheme.typography.titleMedium.withContentDirection(),
        )
    }
    val help = if (state.resolve == null) Res.string.native_conflicts_read_only else Res.string.native_conflicts_help
    Intro(state.fields.isEmpty(), Res.string.native_conflicts_empty, help)
    if (state.syncResult != null && state.fields.any { it.missing }) {
        val message = when {
            !state.syncResult -> Res.string.syncstatus_status_failed
            state.fields.any { it.view && it.missing } -> Res.string.native_sync_guidance_own
            else -> Res.string.native_sync_guidance
        }
        NativeItemsNote(
            message = message,
            title = if (state.syncResult) Res.string.native_conflicts_after_sync else null,
            type = if (state.syncResult) SimpleNote.Type.INFO else SimpleNote.Type.ERROR,
            announce = true,
        )
    }
}

@Composable
private fun Intro(
    empty: Boolean,
    emptyMessage: StringResource,
    help: StringResource,
) {
    if (empty) {
        EmptyView(
            largeArtwork = false,
            icon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null) },
            text = { Text(stringResource(emptyMessage)) },
        )
    } else {
        Text(
            text = stringResource(help),
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium.withContentDirection(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ReviewHeader(
    title: String,
    showLabel: StringResource,
    expanded: Boolean,
    focus: FocusRequester? = null,
    onToggle: () -> Unit,
) {
    FlatItemSimpleExpressive(
        modifier = Modifier.padding(top = 8.dp),
        elevation = 1.dp,
        shapeState = if (expanded) ShapeState.START else ShapeState.ALL,
        rowModifier = (focus?.let { Modifier.focusRequester(it) } ?: Modifier).semantics {
            val toggle = {
                onToggle()
                true
            }
            if (expanded) collapse(action = toggle) else expand(action = toggle)
        },
        leading = { Icon(Icons.Outlined.History, contentDescription = null) },
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = { Text(stringResource(if (expanded) Res.string.hide else showLabel)) },
        trailing = {
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        onClick = onToggle,
    )
}

@Composable
private fun Conflict(
    field: NativeConflict,
    state: NativeReviewState.Conflicts,
    focus: FocusRequester?,
    onChoose: (NativeAlternative) -> Unit,
) {
    var revealed by remember(state.fields, field) { mutableStateOf(false) }
    ReviewHeader(
        title = stringResource(reviewFieldLabel(field.path)),
        showLabel = Res.string.native_conflicts_show,
        expanded = revealed,
        focus = focus,
        onToggle = { revealed = !revealed },
    )
    if (!revealed) return
    val complete = field.complete
    field.alternatives.forEachIndexed { index, version ->
        val last = index == field.alternatives.lastIndex
        ReviewEntry(last) {
            ReviewVersionHeading(version, state, current = version.entry == field.winner)
            NativeReviewFieldValue(
                path = field.path,
                deleted = version.deleted,
                json = version.json,
                folders = state.folders,
                dates = state.dates,
                copy = false,
                missing = version.payload == NativeReviewPayload.Missing,
            )
            if (state.resolve != null && complete) {
                OutlinedButton(
                    modifier = Modifier.align(Alignment.End),
                    onClick = { onChoose(version) },
                ) {
                    Text(stringResource(Res.string.native_conflicts_use))
                }
            } else if (last && !complete) {
                if (state.resolve != null) {
                    Text(
                        stringResource(Res.string.native_conflicts_incomplete),
                        style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                    )
                }
                if (field.missing) {
                    TextButton(
                        modifier = Modifier.align(Alignment.End),
                        enabled = state.onSyncNow != null,
                        onClick = { state.onSyncNow?.invoke() },
                    ) {
                        val label = if (state.onSyncNow == null) {
                            Res.string.syncstatus_status_syncing
                        } else {
                            Res.string.syncstatus_sync_now
                        }
                        Text(stringResource(label))
                    }
                } else {
                    TextButton(modifier = Modifier.align(Alignment.End), onClick = state.refresh) {
                        Text(stringResource(Res.string.retry))
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewEntry(
    last: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    FlatSurfaceExpressive(shapeState = if (last) ShapeState.END else ShapeState.CENTER) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(Dimens.contentPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun ReviewFailure(failure: NativeReviewState.Failed) {
    FlatSimpleNote(
        type = SimpleNote.Type.ERROR,
        text = stringResource(failure.message),
        trailing = { Icon(Icons.Outlined.Refresh, stringResource(Res.string.retry)) },
        onClick = failure.retry,
    )
}

private fun LazyListScope.excludedChanges(state: NativeReviewState.Excluded) {
    val index = state.changes.indexOfFirst { it.entry == state.expanded }
    if (index < 0) {
        items(state.changes, key = { it.entry.toString() }) { ExcludedChange(it, state) }
        return
    }
    val change = state.changes[index]
    items(state.changes.subList(0, index + 1), key = { it.entry.toString() }) { ExcludedChange(it, state) }
    when {
        state.loading -> item { SkeletonItem() }

        state.failure != null -> item { ReviewFailure(state.failure) }

        else -> itemsIndexed(change.paths, key = { _, path -> "${change.entry}:${path.value}" }) { i, path ->
            ReviewEntry(last = i == change.paths.lastIndex) {
                Text(stringResource(reviewFieldLabel(path.value)), style = MaterialTheme.typography.titleSmall)
                NativeReviewFieldValue(
                    path = path.value,
                    deleted = path in change.deleted,
                    json = state.values[path],
                    folders = state.folders,
                    dates = state.dates,
                    copy = true,
                )
            }
        }
    }
    items(state.changes.subList(index + 1, state.changes.size), key = { it.entry.toString() }) {
        ExcludedChange(it, state)
    }
}

@Composable
private fun ExcludedChange(
    change: NativeExcluded,
    state: NativeReviewState.Excluded,
) {
    val expanded = change.entry == state.expanded
    ReviewHeader(
        title = stringResource(
            Res.string.native_excluded_item,
            shortId(change.item),
            shortId(change.device),
            state.dates.formatDateTime(change.time),
        ),
        showLabel = Res.string.native_excluded_show,
        expanded = expanded,
        onToggle = { state.toggle(change) },
    )
}
