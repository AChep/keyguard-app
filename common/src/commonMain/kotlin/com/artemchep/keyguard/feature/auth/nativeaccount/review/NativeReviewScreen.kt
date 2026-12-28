package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatarIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceBadge
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAlternative
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflict
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.cancel
import com.artemchep.keyguard.res.hide
import com.artemchep.keyguard.res.native_conflicts_author
import com.artemchep.keyguard.res.native_conflicts_confirm
import com.artemchep.keyguard.res.native_conflicts_current
import com.artemchep.keyguard.res.native_conflicts_empty
import com.artemchep.keyguard.res.native_conflicts_help
import com.artemchep.keyguard.res.native_conflicts_other
import com.artemchep.keyguard.res.native_conflicts_read_only
import com.artemchep.keyguard.res.native_conflicts_show
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.res.native_conflicts_use
import com.artemchep.keyguard.res.native_device_label
import com.artemchep.keyguard.res.native_excluded_empty
import com.artemchep.keyguard.res.native_excluded_help
import com.artemchep.keyguard.res.native_excluded_item
import com.artemchep.keyguard.res.native_excluded_show
import com.artemchep.keyguard.res.native_excluded_title
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.native_person_unnamed
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.res.unknown
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private class ReviewChoice(
    val field: NativeConflict,
    val version: NativeAlternative,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeReviewScreen(route: NativeReviewRoute) {
    val state = produceNativeReviewState(route)
    // The dialog outlives the lazy row, but never the snapshot that was reviewed.
    var choice by remember(state) { mutableStateOf<ReviewChoice?>(null) }
    val title = when (route) {
        is NativeReviewRoute.Item -> Res.string.native_conflicts_title
        is NativeReviewRoute.Copy -> Res.string.native_excluded_title
    }
    val scroll = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scroll,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(title)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scroll,
            )
        },
    ) {
        when (state) {
            NativeReviewState.Loading -> item { SkeletonItem() }

            is NativeReviewState.Failed -> item { ReviewFailure(state) }

            is NativeReviewState.Conflicts -> {
                item {
                    val help = if (state.resolve == null) {
                        Res.string.native_conflicts_read_only
                    } else {
                        Res.string.native_conflicts_help
                    }
                    Intro(state.fields.isEmpty(), Res.string.native_conflicts_empty, help)
                }
                items(state.fields, key = { it.view.toString() + it.path }) { field ->
                    Conflict(field, state) { choice = ReviewChoice(field, it) }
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
    val pending = choice ?: return
    if (state is NativeReviewState.Conflicts && state.resolve != null) {
        ReviewConfirmation(pending, state, onDismiss = { choice = null })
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
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ReviewHeader(
    title: String,
    showLabel: StringResource,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    FlatItemSimpleExpressive(
        modifier = Modifier.padding(top = 8.dp),
        elevation = 1.dp,
        shapeState = if (expanded) ShapeState.START else ShapeState.ALL,
        rowModifier = Modifier.semantics {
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
    onChoose: (NativeAlternative) -> Unit,
) {
    var revealed by remember(field) { mutableStateOf(false) }
    ReviewHeader(
        title = stringResource(reviewFieldLabel(field.path)),
        showLabel = Res.string.native_conflicts_show,
        expanded = revealed,
        onToggle = { revealed = !revealed },
    )
    if (!revealed) return
    val complete = field.complete
    field.alternatives.forEachIndexed { index, version ->
        val last = index == field.alternatives.lastIndex
        ReviewEntry(last) {
            VersionHeading(version, state, current = version.entry == field.winner)
            NativeReviewFieldValue(
                path = field.path,
                deleted = version.deleted,
                json = version.json,
                folders = state.folders,
                dates = state.dates,
                copy = false,
            )
            if (state.resolve != null && complete) {
                OutlinedButton(
                    modifier = Modifier.align(Alignment.End),
                    onClick = { onChoose(version) },
                ) {
                    Text(stringResource(Res.string.native_conflicts_use))
                }
            } else if (last && !complete) {
                TextButton(modifier = Modifier.align(Alignment.End), onClick = state.refresh) {
                    Text(stringResource(Res.string.retry))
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
private fun ReviewConfirmation(
    choice: ReviewChoice,
    state: NativeReviewState.Conflicts,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(reviewFieldLabel(choice.field.path)), maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            ReviewConfirmationContent(choice.version, state, current = choice.version.entry == choice.field.winner)
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                state.resolve?.invoke(choice.field, choice.version.entry)
            }) { Text(stringResource(Res.string.native_conflicts_use)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) }
        },
    )
}

@Composable
internal fun ReviewConfirmationContent(
    version: NativeAlternative,
    state: NativeReviewState.Conflicts,
    current: Boolean,
) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VersionHeading(version, state, current)
        Text(stringResource(Res.string.native_conflicts_confirm))
    }
}

@Composable
private fun VersionHeading(
    version: NativeAlternative,
    state: NativeReviewState.Conflicts,
    current: Boolean,
) {
    val person = state.people[version.author]
    val author = when {
        person?.isOwn == true -> stringResource(Res.string.native_people_you)
        person != null -> state.names[person.id] ?: person.name ?: stringResource(Res.string.native_person_unnamed)
        else -> version.author?.let(::shortId) ?: stringResource(Res.string.unknown)
    }
    val device = person?.devices?.firstOrNull { it.id == version.device }?.label
        ?: stringResource(Res.string.native_device_label, shortId(version.device))
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (person != null) {
            val avatar = nativePersonAvatar(person, person.name ?: author)
            NativePersonAvatarIcon(avatar.initials, avatar.accentSeed, person.active)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (current) {
                KeyguardDeviceBadge(text = stringResource(Res.string.native_conflicts_current))
            } else {
                Text(stringResource(Res.string.native_conflicts_other), style = MaterialTheme.typography.labelMedium)
            }
            val time = state.dates.formatDateTime(version.time)
            Text(
                text = stringResource(Res.string.native_conflicts_author, author, device, time),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
