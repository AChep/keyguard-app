package com.artemchep.keyguard.feature.sync

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AnchoredPopup
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.LeMOdelBottomSheet
import com.artemchep.keyguard.ui.ProvideScaffoldLocalValues
import com.artemchep.keyguard.ui.time.SharedRelativeTimeClock
import org.jetbrains.compose.resources.stringResource

private val PopoverMaxHeight = 560.dp

// The default one of the list.
private val PlacementSpec = spring(
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntOffset.VisibilityThreshold,
)

@Composable
fun SyncStatusScreen(
    args: SyncStatusRoute.Args,
) {
    SyncStatusScreen(
        args = args,
        loadableState = produceSyncStatusState(),
    )
}

@Composable
internal fun SyncStatusScreen(
    args: SyncStatusRoute.Args,
    loadableState: Loadable<SyncStatusState>,
) {
    // The accounts whose devices show. Outside of the sheet, as after a
    // rotation the popup may show in another one.
    val expandedState = rememberSaveable { mutableStateOf(emptySet<String>()) }
    val updatedOnClose by rememberUpdatedState(loadableState.getOrNull()?.onClose)
    val onDismissRequest = {
        updatedOnClose?.invoke()
        Unit
    }
    when (args.presentation) {
        SyncStatusRoute.Presentation.SHEET -> {
            LeMOdelBottomSheet(
                visible = true,
                onDismissRequest = onDismissRequest,
            ) { contentPadding ->
                SyncStatusContent(
                    loadableState = loadableState,
                    expandedState = expandedState,
                    contentPadding = contentPadding,
                )
            }
        }

        SyncStatusRoute.Presentation.POPOVER -> {
            // The state loads in a frame or two. Waiting for it keeps the
            // popover from changing its size while it appears.
            if (loadableState is Loadable.Ok) {
                AnchoredPopup(
                    anchor = args.anchor,
                    onDismissRequest = onDismissRequest,
                ) {
                    SyncStatusContent(
                        modifier = Modifier
                            .heightIn(max = PopoverMaxHeight),
                        loadableState = loadableState,
                        expandedState = expandedState,
                        contentPadding = PaddingValues(top = 8.dp),
                    )
                }
            }
        }
    }
}

/**
 * The items are expressive, like on the other screens that group them,
 * whether or not the popup opens over one.
 */
@Composable
private fun SyncStatusContent(
    loadableState: Loadable<SyncStatusState>,
    expandedState: MutableState<Set<String>>,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) = ProvideScaffoldLocalValues(
    expressive = true,
) {
    val state = loadableState.getOrNull()
    if (state != null) {
        SharedRelativeTimeClock {
            SyncStatusList(
                modifier = modifier,
                state = state,
                expandedState = expandedState,
                contentPadding = contentPadding,
            )
        }
    } else {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(160.dp),
            contentAlignment = Alignment.Center,
        ) {
            KeyguardLoadingIndicator()
        }
    }
}

@Composable
private fun SyncStatusList(
    state: SyncStatusState,
    expandedState: MutableState<Set<String>>,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    // How many lists of devices open or close now.
    val movingState = remember { mutableIntStateOf(0) }
    LazyColumn(
        modifier = modifier
            .fillMaxWidth(),
        contentPadding = contentPadding,
    ) {
        item(key = "header") {
            SyncStatusHeader(
                state = state,
            )
        }
        syncStatusIssues(state.issues)
        syncStatusAccounts(state.accounts, expandedState, movingState)
        item(key = "footer") {
            Spacer(
                modifier = Modifier
                    .height(16.dp),
            )
        }
    }
}

private fun LazyListScope.syncStatusIssues(
    issues: List<SyncStatusState.Issue>,
) {
    if (issues.isEmpty()) {
        return
    }
    item(key = "issues.header") {
        Section(
            modifier = Modifier
                .animateItem(),
            text = stringResource(Res.string.syncstatus_needs_attention),
        )
    }
    itemGroup(
        items = issues,
        key = { "issue." + it.key },
    ) { issue ->
        SyncStatusIssueItem(
            modifier = Modifier
                .animateItem(),
            issue = issue,
        )
    }
}

private fun LazyListScope.syncStatusAccounts(
    accounts: List<SyncStatusState.Account>,
    expandedState: MutableState<Set<String>>,
    movingState: MutableIntState,
) {
    if (accounts.isEmpty()) {
        return
    }
    item(key = "accounts.divider") {
        Section(
            modifier = Modifier
                .animateItem(),
            divider = false,
        )
    }
    itemGroup(
        items = accounts,
        key = { "account." + it.key },
    ) { account ->
        SyncStatusAccountItem(
            modifier = Modifier
                .animateItem(
                    // A list moves the rows under it as it opens. With an animation
                    // of their own they would trail behind, over the devices.
                    placementSpec = if (movingState.intValue > 0) null else PlacementSpec,
                ),
            account = account,
            expanded = account.key in expandedState.value,
            onToggle = {
                val keys = expandedState.value
                expandedState.value = if (account.key in keys) keys - account.key else keys + account.key
            },
            onMove = { moving ->
                movingState.intValue += if (moving) 1 else -1
            },
        )
    }
}
