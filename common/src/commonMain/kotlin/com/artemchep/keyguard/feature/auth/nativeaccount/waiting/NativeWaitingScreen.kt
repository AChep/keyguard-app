package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.SyncFab
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.navigationNextEntryOrNull
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_items_restricted_text
import com.artemchep.keyguard.res.native_sync_guidance
import com.artemchep.keyguard.res.native_sync_guidance_own
import com.artemchep.keyguard.res.native_waiting_after_sync
import com.artemchep.keyguard.res.native_waiting_earlier
import com.artemchep.keyguard.res.native_waiting_earlier_text
import com.artemchep.keyguard.res.native_waiting_empty
import com.artemchep.keyguard.res.native_waiting_failed
import com.artemchep.keyguard.res.native_waiting_headline
import com.artemchep.keyguard.res.native_waiting_other
import com.artemchep.keyguard.res.native_waiting_other_text
import com.artemchep.keyguard.res.native_waiting_title
import com.artemchep.keyguard.res.native_waiting_values
import com.artemchep.keyguard.res.native_waiting_values_text
import com.artemchep.keyguard.res.syncstatus_status_failed
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private const val DOCK_FONT_SCALE = 1.3f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeWaitingScreen(state: NativeWaitingState) {
    val ready = state as? NativeWaitingState.Ready
    val detail = if (LocalHasDetailPane.current) navigationNextEntryOrNull()?.route as? VaultViewRoute else null
    val selected = if (ready != null && detail != null) ready.selectedRow(detail) else null
    // The item in the adjacent pane already offers Sync now.
    val action = ready.takeIf { selected == null }
    val title = if (ready?.unnamedOnly == true) Res.string.native_waiting_headline else Res.string.native_waiting_title
    val behavior = ToolbarBehavior.behavior()
    val dock = LocalDensity.current.fontScale > DOCK_FONT_SCALE
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topAppBarScrollBehavior = behavior,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(title)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = behavior,
            )
        },
        floatingActionState = rememberUpdatedState(
            action?.takeUnless { dock }?.let { FabState(onClick = it.onSyncNow, model = null) },
        ),
        floatingActionButton = {
            if (!dock && action != null) SyncFab(syncing = action.onSyncNow == null)
        },
        bottomBar = {
            if (dock && action != null) WaitingSyncButton(action.onSyncNow)
        },
    ) {
        waitingContent(state, selected)
    }
}

private fun LazyListScope.waitingContent(
    state: NativeWaitingState,
    selected: NativeWaitingState.Row?,
) {
    when (state) {
        NativeWaitingState.Loading -> nativeItemsLoading()

        NativeWaitingState.Empty -> item { NativeItemsEmpty(Res.string.native_waiting_empty) }

        NativeWaitingState.Restricted -> item { NativeItemsNote(Res.string.native_items_restricted_text) }

        is NativeWaitingState.Failed -> item {
            NativeAccountLoadError(Res.string.native_waiting_failed, state.retry)
        }

        is NativeWaitingState.Ready -> waitingItems(state, selected)
    }
}

@Composable
private fun WaitingSyncButton(onSyncNow: (() -> Unit)?) {
    Row(
        modifier = Modifier.widthIn(max = screenMaxWidth)
            .fillMaxWidth()
            .background(LocalSurfaceColor.current)
            .navigationBarsPadding()
            .padding(horizontal = Dimens.buttonHorizontalPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Button(onClick = { onSyncNow?.invoke() }, enabled = onSyncNow != null) {
            Icon(Icons.Outlined.Sync, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(
                    if (onSyncNow != null) Res.string.syncstatus_sync_now else Res.string.syncstatus_status_syncing,
                ),
            )
        }
    }
}

private fun NativeWaitingState.Ready.selectedRow(route: VaultViewRoute): NativeWaitingState.Row? {
    fun matches(row: NativeWaitingState.Row) = row.id == route.itemId && row.collectionId == route.expectedCollectionId
    return missing.firstOrNull(::matches) ?: earlier.firstOrNull(::matches)
}

private fun LazyListScope.waitingItems(
    state: NativeWaitingState.Ready,
    chosen: NativeWaitingState.Row?,
) {
    // A retry can affect hundreds of items. Show its result before the list.
    val feedback = state.failure != null || state.afterSync
    if (feedback) item { WaitingGuidance(state) }
    waitingGroup(state.missing, chosen, Res.string.native_waiting_values, Res.string.native_waiting_values_text)
    waitingGroup(state.earlier, chosen, Res.string.native_waiting_earlier, Res.string.native_waiting_earlier_text)
    if (state.other) {
        item {
            if (!state.unnamedOnly) {
                Section(
                    modifier = Modifier.semantics { heading() },
                    text = stringResource(Res.string.native_waiting_other),
                )
            }
            NativeItemsCaption(Res.string.native_waiting_other_text)
        }
    }
    if (!feedback) {
        item {
            Section()
            WaitingGuidance(state)
        }
    }
}

@Composable
private fun WaitingGuidance(state: NativeWaitingState.Ready) {
    val failure = state.failure
    val title = when {
        failure != null -> Res.string.syncstatus_status_failed
        state.afterSync -> Res.string.native_waiting_after_sync
        else -> null
    }
    val text = when {
        failure != null -> failure.waitingMessage
        state.privateChanges -> Res.string.native_sync_guidance_own
        else -> Res.string.native_sync_guidance
    }
    NativeItemsNote(
        message = text,
        title = title,
        type = if (failure == null) SimpleNote.Type.INFO else SimpleNote.Type.ERROR,
        announce = title != null,
    )
}

private fun LazyListScope.waitingGroup(
    rows: List<NativeWaitingState.Row>,
    selection: NativeWaitingState.Row?,
    title: StringResource,
    description: StringResource,
) {
    if (rows.isEmpty()) return
    item { Section(modifier = Modifier.semantics { heading() }, text = stringResource(title)) }
    itemGroup(rows, key = { it.id }) { row ->
        NativeItemRow(
            type = row.type,
            title = row.title,
            chosen = selection == row,
            onClick = row.onClick,
            text = row.collection?.let { name ->
                { Text(name, style = LocalTextStyle.current.withContentDirection()) }
            },
        )
    }
    item { NativeItemsCaption(description) }
}

@Preview
@Composable
private fun NativeWaitingPreview() {
    WizardPreview {
        NativeWaitingScreen(
            NativeWaitingState.Ready(
                missing = persistentListOf(
                    NativeWaitingState.Row("a", "Home Wi-Fi", "Household", DSecret.Type.Login) {},
                ),
                earlier = persistentListOf(
                    NativeWaitingState.Row("b", "Travel insurance", "Travel", DSecret.Type.SecureNote) {},
                ),
                other = false,
                privateChanges = false,
                afterSync = false,
                onSyncNow = {},
            ),
        )
    }
}
