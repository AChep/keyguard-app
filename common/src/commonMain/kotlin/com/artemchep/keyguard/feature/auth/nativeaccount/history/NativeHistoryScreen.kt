package com.artemchep.keyguard.feature.auth.nativeaccount.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountShowMore
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatarIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemsNote
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.nativeItemsLoading
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceBadge
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardListScaffold
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.generic_list_separator
import com.artemchep.keyguard.res.native_collection_only_you
import com.artemchep.keyguard.res.native_history_changed
import com.artemchep.keyguard.res.native_history_edit_time
import com.artemchep.keyguard.res.native_history_empty
import com.artemchep.keyguard.res.native_history_failed
import com.artemchep.keyguard.res.native_history_favorite
import com.artemchep.keyguard.res.native_history_help
import com.artemchep.keyguard.res.native_history_more_failed
import com.artemchep.keyguard.res.native_history_partial
import com.artemchep.keyguard.res.native_history_received
import com.artemchep.keyguard.res.native_history_title
import com.artemchep.keyguard.res.native_item_reopen_text
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.notes
import com.artemchep.keyguard.res.password
import com.artemchep.keyguard.res.show_more
import com.artemchep.keyguard.ui.EndOrBelowLayout
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.stringResource

private const val MAX_INLINE_FONT_SCALE = 1.4f

@Composable
internal fun NativeHistoryContent(state: NativeHistoryState) {
    var expanded by remember(state is NativeHistoryState.Content) { mutableStateOf<String?>(null) }
    KeyguardListScaffold(Res.string.native_history_title) {
        when (state) {
            NativeHistoryState.Loading -> nativeItemsLoading()

            NativeHistoryState.Restricted -> item {
                NativeItemsNote(Res.string.native_item_reopen_text)
            }

            is NativeHistoryState.Failed -> item {
                NativeAccountLoadError(Res.string.native_history_failed, state.retry)
            }

            is NativeHistoryState.Content -> historyItems(state, expanded) { id ->
                expanded = id.takeUnless { it == expanded }
            }
        }
    }
}

private fun LazyListScope.historyItems(
    state: NativeHistoryState.Content,
    expanded: String?,
    toggle: (String) -> Unit,
) {
    item("item") { HistoryHeading(state.title, state.collection) }
    if (state.partial) {
        item("partial") {
            NativeItemsNote(Res.string.native_history_partial)
        }
    }
    if (state.days.isEmpty()) {
        item { NativeAccountEmpty(Res.string.native_history_empty, largeArtwork = false) }
        return
    }
    for (day in state.days) {
        item("day:${day.id}", contentType = "day") {
            Section(modifier = Modifier.semantics { heading() }, text = day.date)
        }
        itemGroup(day.rows, key = { it.id }, contentType = { "event" }) { row ->
            HistoryEvent(row, expanded == row.id) { toggle(row.id) }
        }
    }
    state.more?.let { more ->
        item("more") {
            when (more) {
                is NativeHistoryState.More.Ready -> NativeAccountShowMore(Res.string.show_more, more.load)

                NativeHistoryState.More.Loading -> SkeletonItem()

                is NativeHistoryState.More.Failed -> NativeAccountLoadError(
                    Res.string.native_history_more_failed,
                    more.retry,
                )
            }
        }
    }
    item("help") {
        Text(
            text = stringResource(Res.string.native_history_help),
            modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding, vertical = 16.dp),
            style = MaterialTheme.typography.bodySmall.withContentDirection(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HistoryHeading(
    title: String,
    collection: String?,
) {
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.withContentDirection(),
            modifier = Modifier.semantics { heading() },
        )
        collection?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HistoryEvent(
    row: NativeHistoryState.Row,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val large = LocalDensity.current.fontScale > MAX_INLINE_FONT_SCALE
    FlatItemSimpleExpressive(
        rowModifier = Modifier.semantics {
            val toggle = {
                onToggle()
                true
            }
            if (expanded) collapse(action = toggle) else expand(action = toggle)
        },
        leading = if (large || row.avatar == null) {
            null
        } else {
            { NativePersonAvatarIcon(row.avatar.initials, row.avatar.accentSeed, row.active) }
        },
        title = {
            if (large) {
                Actor(row.actor)
                ReceivedTime(row.received)
            } else {
                EndOrBelowLayout(keepWords = true, end = { ReceivedTime(row.received) }) {
                    Actor(row.actor)
                }
            }
        },
        text = {
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            Text(
                text = row.summary,
                style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                color = MaterialTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(row.device, style = MaterialTheme.typography.bodySmall.withContentDirection(), color = color)
                if (row.personal) KeyguardDeviceBadge(stringResource(Res.string.native_collection_only_you))
            }
            if (expanded) {
                HistoryDetails(row)
            }
        },
        trailing = {
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                modifier = Modifier.align(Alignment.Top).padding(top = if (large) 10.dp else 2.dp),
            )
        },
        onClick = onToggle,
    )
}

@Composable
private fun Actor(name: String) {
    Text(text = name, fontWeight = FontWeight.SemiBold, style = LocalTextStyle.current.withContentDirection())
}

@Composable
private fun ReceivedTime(time: String) {
    Text(
        text = stringResource(Res.string.native_history_received, time),
        style = MaterialTheme.typography.labelMedium.withContentDirection(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun HistoryDetails(row: NativeHistoryState.Row) {
    Column(
        modifier = Modifier.padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (detail in row.details) {
            Text(text = detail, style = MaterialTheme.typography.bodyMedium.withContentDirection())
        }
        Text(
            text = stringResource(Res.string.native_history_edit_time),
            style = MaterialTheme.typography.labelMedium.withContentDirection(),
            color = MaterialTheme.colorScheme.primary,
        )
        Text(text = row.edited, style = MaterialTheme.typography.bodyMedium.withContentDirection())
    }
}

@Preview
@Composable
private fun NativeHistoryPreview() {
    WizardPreview {
        val changed = stringResource(Res.string.native_history_changed)
        val fields = listOf(stringResource(Res.string.password), stringResource(Res.string.notes))
            .joinToString(stringResource(Res.string.generic_list_separator))
        val marta = NativeHistoryState.Row(
            id = "1",
            actor = "Marta",
            avatar = NativePersonAvatar("MA", "marta"),
            active = true,
            device = "MacBook Air",
            personal = false,
            received = "10:42",
            edited = "Dec 28, 2026, 10:36",
            summary = stringResource(Res.string.generic_detail_pair, changed, fields),
            details = emptyList(),
        )
        val you = NativeHistoryState.Row(
            id = "2",
            actor = stringResource(Res.string.native_people_you),
            avatar = NativePersonAvatar("YO", "you"),
            active = true,
            device = "Pixel 9",
            personal = true,
            received = "09:13",
            edited = "Dec 27, 2026, 15:22",
            summary = stringResource(
                Res.string.generic_detail_pair,
                changed,
                stringResource(Res.string.native_history_favorite),
            ),
            details = emptyList(),
        )
        NativeHistoryContent(
            NativeHistoryState.Content(
                title = "Home Wi-Fi",
                collection = "Household",
                partial = true,
                days = listOf(NativeHistoryState.Day("1", "Dec 28, 2026", listOf(marta, you))),
                more = NativeHistoryState.More.Ready {},
            ),
        )
    }
}
