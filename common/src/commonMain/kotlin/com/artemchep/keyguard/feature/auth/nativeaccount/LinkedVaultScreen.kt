package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.applink.AppLinkRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncRoute
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.platform.leNavigationBars
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import com.artemchep.keyguard.provider.nativeaccount.pairing.FirstSyncState
import com.artemchep.keyguard.provider.nativeaccount.pairing.FirstVaultSync
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationOverview
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_other_devices_section_title
import com.artemchep.keyguard.res.linked_vault_first_sync_accepted_title
import com.artemchep.keyguard.res.linked_vault_first_sync_awaiting_confirmation
import com.artemchep.keyguard.res.linked_vault_first_sync_rejected_hint
import com.artemchep.keyguard.res.linked_vault_first_sync_rejected_title
import com.artemchep.keyguard.res.linked_vault_first_sync_sending_hint
import com.artemchep.keyguard.res.linked_vault_first_sync_sending_title
import com.artemchep.keyguard.res.linked_vault_first_sync_sent_title
import com.artemchep.keyguard.res.linked_vault_first_sync_view_action
import com.artemchep.keyguard.res.linked_vault_first_sync_waiting
import com.artemchep.keyguard.res.linked_vault_receive_empty
import com.artemchep.keyguard.res.linked_vault_receive_refresh_action
import com.artemchep.keyguard.res.linked_vault_review_action
import com.artemchep.keyguard.res.linked_vault_send_empty
import com.artemchep.keyguard.res.linked_vault_send_intro
import com.artemchep.keyguard.res.linked_vault_send_pairing_code_action
import com.artemchep.keyguard.res.linked_vault_send_refresh_action
import com.artemchep.keyguard.res.linked_vault_setup_enable
import com.artemchep.keyguard.res.linked_vault_title
import com.artemchep.keyguard.res.native_sync_add_device
import com.artemchep.keyguard.res.pref_item_app_link_title
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.ui.DefaultProgressBar
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.button.TooltipIconButton
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.surface.LocalBackgroundManager
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.util.HorizontalDivider
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.currentKoinScope

/** Only an unlocked, full vault surface observes this. No invitation data goes to notifications. */
@Composable
internal fun LinkedVaultEntry(overview: InvitationOverview? = linkedVaultOverview()) {
    if (overview == null) return
    when {
        overview.hasPending -> LinkedVaultInbox(overview)
        overview.firstSync != null -> FirstSyncEntry(overview.firstSync)
    }
}

/** The vault list only shows progress after accepting an invitation. */
@Composable
internal fun LinkedVaultFirstSync(overview: InvitationOverview? = linkedVaultOverview()) {
    val first = overview?.firstSync ?: return
    // The vault list scrolls behind the scaffold's bottom slot, even with content padding.
    Column(
        Modifier.fillMaxWidth()
            .background(LocalBackgroundManager.current.colorHighest)
            .windowInsetsPadding(WindowInsets.leNavigationBars.only(WindowInsetsSides.Bottom)),
    ) {
        HorizontalDivider()
        Column(
            Modifier.align(Alignment.CenterHorizontally).widthIn(max = screenMaxWidth).padding(vertical = 6.dp),
        ) {
            FirstSyncEntry(first, compact = true)
        }
    }
}

@Composable
internal fun LinkedVaultInbox(overview: InvitationOverview) {
    val controller = LocalNavigationController.current
    val pending = overview.hasPending
    val status = if (pending) null else overview.peers.receivingStatus()
    FlatItemSimpleExpressive(
        elevation = 1.dp,
        title = {
            Text(stringResource(if (pending) Res.string.linked_vault_review_action else Res.string.linked_vault_title))
        },
        text = status?.let { { Text(stringResource(it)) } },
        leading = {
            val icon = if (pending) Icons.Outlined.MarkEmailUnread else Icons.Outlined.MailOutline
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        },
        trailing = { ChevronIcon() },
        onClick = { controller.queue(NavigationIntent.NavigateToRoute(LinkedVaultRoute())) },
    )
}

@Composable
private fun FirstSyncEntry(
    first: FirstVaultSync,
    compact: Boolean = false,
) {
    val invitations = currentKoinScope().get<LinkedVaultInvitations>()
    val controller = LocalNavigationController.current
    FirstSyncBanner(first, compact) {
        val state = first.state
        if (state !is FirstSyncState.SendingAcceptance) {
            controller.queue(NavigationIntent.NavigateToRoute(NativeAccountSyncRoute(first.accountId)))
        } else if (!invitations.retryAcceptance(state.route)) {
            controller.queue(NavigationIntent.NavigateToRoute(AppLinkRoute))
        }
    }
}

@Composable
internal fun FirstSyncBanner(
    first: FirstVaultSync,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val name = first.name.ifBlank { stringResource(first.type.labelRes) }
    val state = first.state
    val title = when (state) {
        is FirstSyncState.SendingAcceptance -> Res.string.linked_vault_first_sync_sending_title
        FirstSyncState.AwaitingConfirmation -> Res.string.linked_vault_first_sync_sent_title
        FirstSyncState.AwaitingFirstSync -> Res.string.linked_vault_first_sync_accepted_title
        FirstSyncState.Rejected -> Res.string.linked_vault_first_sync_rejected_title
    }
    FlatItemSimpleExpressive(
        elevation = 1.dp,
        rowModifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        title = { Text(stringResource(title, name), style = MaterialTheme.typography.titleMedium) },
        text = {
            when (state) {
                is FirstSyncState.SendingAcceptance -> Unit

                FirstSyncState.Rejected ->
                    Text(stringResource(Res.string.linked_vault_first_sync_rejected_hint, first.sender))

                FirstSyncState.AwaitingConfirmation -> Text(
                    stringResource(Res.string.linked_vault_first_sync_awaiting_confirmation, first.sender),
                    style = MaterialTheme.typography.labelLarge,
                )

                FirstSyncState.AwaitingFirstSync -> Text(
                    stringResource(Res.string.linked_vault_first_sync_waiting),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (!compact) FirstSyncDetails(first)
        },
        leading = {
            if (state is FirstSyncState.SendingAcceptance) {
                KeyguardLoadingIndicator(Modifier.size(24.dp))
            } else {
                Icon(Icons.Outlined.Schedule, null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        trailing = if (compact) {
            {
                if (state is FirstSyncState.SendingAcceptance && state.connected) {
                    Icon(Icons.Outlined.Refresh, stringResource(Res.string.retry))
                } else {
                    ChevronIcon()
                }
            }
        } else {
            null
        },
        onClick = onClick,
    )
}

@Composable
private fun FirstSyncDetails(first: FirstVaultSync) {
    val state = first.state
    val action = if (state is FirstSyncState.SendingAcceptance) {
        val text = if (state.connected) {
            stringResource(Res.string.linked_vault_first_sync_sending_hint, first.sender)
        } else {
            textResource(invitationOfflineStatus.text)
        }
        Text(text)
        if (state.connected) Res.string.retry else Res.string.pref_item_app_link_title
    } else {
        if (state != FirstSyncState.Rejected) Text(stringResource(firstSyncGuidance(first.storage), first.sender))
        Res.string.linked_vault_first_sync_view_action
    }
    Text(
        stringResource(action),
        modifier = Modifier.padding(top = 8.dp),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
internal fun LinkedVaultScreen(accountId: String?) {
    LinkedVaultContent(sending = accountId != null, state = produceLinkedVaultState(accountId)) {
        FirstSyncEntry(it)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LinkedVaultContent(
    sending: Boolean,
    state: Loadable<LinkedVaultState>,
    firstSync: @Composable (FirstVaultSync) -> Unit,
) {
    val behavior = ToolbarBehavior.behavior()
    val title = if (sending) Res.string.native_sync_add_device else Res.string.linked_vault_title
    val content = state.getOrNull()
    ScaffoldColumn(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = behavior,
        overlay = { DefaultProgressBar(visible = content?.busy == true) },
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(title)) },
                navigationIcon = { NavigationIcon() },
                actions = { if (content != null) RefreshInvitations(content, sending) },
                scrollBehavior = behavior,
            )
        },
    ) {
        state.fold(
            ifLoading = { SkeletonItem() },
            ifOk = { model ->
                model.firstSyncs.forEach {
                    firstSync(it)
                    Section()
                }
                if (sending) SenderIntroduction(model.rows.isEmpty())
                val showReadiness = model.firstSyncs.isEmpty() || model.onEnable != null
                if (!sending && !model.hasPending && showReadiness) {
                    InboxReadiness(model)
                }
                ItemGroup {
                    model.rows.forEach { row ->
                        item { LinkedVaultRow(row, model.busy) }
                    }
                }
                if (model.codeActions.isNotEmpty()) {
                    Section()
                    FlatDropdownSimpleExpressive(
                        elevation = 1.dp,
                        leading = { Icon(Icons.Outlined.QrCode2, null) },
                        title = { Text(stringResource(Res.string.linked_vault_send_pairing_code_action)) },
                        dropdown = model.codeActions,
                        enabled = !model.busy,
                    )
                }
            },
        )
    }
}

@Composable
private fun RefreshInvitations(
    state: LinkedVaultState,
    sending: Boolean,
) {
    val refresh = state.onRefresh ?: return
    val label = if (sending) {
        Res.string.linked_vault_send_refresh_action
    } else {
        Res.string.linked_vault_receive_refresh_action
    }
    TooltipIconButton(Icons.Outlined.Refresh, stringResource(label), refresh, enabled = !state.busy)
}

@Composable
private fun SenderIntroduction(empty: Boolean) {
    Text(
        text = stringResource(if (empty) Res.string.linked_vault_send_empty else Res.string.linked_vault_send_intro),
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding).padding(bottom = 16.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun InboxReadiness(state: LinkedVaultState) {
    Column(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(Res.string.linked_vault_receive_empty), style = MaterialTheme.typography.titleMedium)
        state.receiving?.let { InvitationStatus(it) }
        state.onEnable?.let {
            FilledTonalButton(onClick = it, enabled = !state.busy) {
                Text(stringResource(Res.string.linked_vault_setup_enable))
            }
        }
    }
    if (state.rows.isNotEmpty()) Section(text = stringResource(Res.string.app_link_other_devices_section_title))
}
