package com.artemchep.keyguard.feature.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AnchoredPopup
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.LeMOdelBottomSheet
import com.artemchep.keyguard.ui.ProvideScaffoldLocalValues
import org.jetbrains.compose.resources.stringResource

private val PopoverMaxHeight = 560.dp

@Composable
fun SyncStatusScreen(
    args: SyncStatusRoute.Args,
) {
    val loadableState = produceSyncStatusState()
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
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) = ProvideScaffoldLocalValues(
    expressive = true,
) {
    val state = loadableState.getOrNull()
    if (state != null) {
        SyncStatusList(
            modifier = modifier,
            state = state,
            contentPadding = contentPadding,
        )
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
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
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
        syncStatusAccounts(state.accounts)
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
    itemsIndexed(
        items = issues,
        key = { _, issue -> "issue." + issue.key },
    ) { index, issue ->
        SyncStatusIssueItem(
            modifier = Modifier
                .animateItem(),
            issue = issue,
            shapeState = getShapeState(issues, index) { _, _ -> true },
        )
    }
}

private fun LazyListScope.syncStatusAccounts(
    accounts: List<SyncStatusState.Account>,
) {
    if (accounts.isEmpty()) {
        return
    }
    item(key = "accounts.divider") {
        Section(
            modifier = Modifier
                .animateItem(),
            expressive = true,
        )
    }
    itemsIndexed(
        items = accounts,
        key = { _, account -> "account." + account.key },
    ) { index, account ->
        SyncStatusAccountItem(
            modifier = Modifier
                .animateItem(),
            account = account,
            shapeState = getShapeState(accounts, index) { _, _ -> true },
        )
    }
}
