@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesInfoSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardStatusDot
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardSyncRoute
import com.artemchep.keyguard.feature.keyguardsync.devices.color
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_connection_title
import com.artemchep.keyguard.res.native_storage_section_title
import com.artemchep.keyguard.res.native_sync_add_device
import com.artemchep.keyguard.res.sync
import com.artemchep.keyguard.res.syncstatus_status_syncing
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.SyncIcon
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.time.SharedRelativeTimeClock
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeAccountSyncScreen(accountId: String) {
    val loadableState = produceNativeAccountSyncScreenState(
        accountId = accountId,
    )
    NativeAccountSyncContent(
        loadableState = loadableState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeAccountSyncContent(loadableState: Loadable<NativeAccountSyncState>) {
    val scrollBehavior = ToolbarBehavior.behavior()
    val state = loadableState.getOrNull()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.sync),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
        // Sync now, which waits while a sync runs; none once this device can no longer sync.
        floatingActionState = rememberUpdatedState(
            newValue = state
                ?.takeIf { it.onSyncNow != null || it.syncing }
                ?.let { FabState(onClick = it.onSyncNow, model = null) },
        ),
        floatingActionButton = {
            SyncFab(syncing = state?.syncing == true)
        },
    ) {
        loadableState.fold(
            ifLoading = {
                repeat(2) {
                    SkeletonItem()
                }
            },
            ifOk = { value ->
                SharedRelativeTimeClock {
                    NativeAccountSyncBody(state = value)
                }
            },
        )
    }
}

@Composable
private fun FabScope.SyncFab(syncing: Boolean) {
    val label = stringResource(
        if (syncing) Res.string.syncstatus_status_syncing else Res.string.syncstatus_sync_now,
    )
    DefaultFab(
        modifier = Modifier.semantics {
            contentDescription = label
            if (syncing) disabled()
        },
        icon = {
            SyncIcon(
                rotating = syncing && rememberMotionEnabled(),
            )
        },
        text = {
            Text(label)
        },
    )
}

/**
 * The route, the headline, and the sections: the other devices with what waits to be sent to each,
 * the relay, the activity (the last check of the mailbox, and what waits here, each only where
 * there is something to say), what the account takes here, and how sync works.
 */
@Composable
private fun NativeAccountSyncBody(state: NativeAccountSyncState) {
    KeyguardSyncRoute(
        state = state.route,
    )
    NativeAccountSyncHeadline(
        state = state,
    )
    NativeAccountSyncAddDevice(
        onAddDevice = state.onAddDevice,
    )
    NativeAccountSyncDevices(
        devices = state.devices,
    )
    Spacer(Modifier.height(16.dp))
    NativeAccountSyncRelay(
        relay = state.relay,
        status = state.relay.status.takeUnless { it == state.title },
        error = state.relay.error.takeUnless { it == state.text },
        onClick = state.onRelaySettings,
    )
    NativeAccountSyncActivity(
        state = state,
    )
    val storage = state.storage
    if (storage != null) {
        Section(
            text = stringResource(Res.string.native_storage_section_title),
        )
        NativeAccountSyncStorage(
            storage = storage,
        )
    }
    KeyguardDevicesInfoSection(
        notes = state.notes,
    )
}

/** Adds the account to another device, under the headline of an account that has no other one. */
@Composable
private fun NativeAccountSyncAddDevice(onAddDevice: (() -> Unit)?) {
    if (onAddDevice == null) {
        return
    }
    Spacer(Modifier.height(16.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        FilledTonalButton(
            onClick = onAddDevice,
        ) {
            Icon(
                modifier = Modifier
                    .size(ButtonDefaults.IconSize),
                imageVector = Icons.Outlined.Add,
                contentDescription = null,
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(
                text = stringResource(Res.string.native_sync_add_device),
            )
        }
    }
}

/** The headline in the color of its health, why, and how this device reaches the others. */
@Composable
private fun NativeAccountSyncHeadline(state: NativeAccountSyncState) {
    val motionScheme = MaterialTheme.motionScheme
    val dotColor by animateColorAsState(
        targetValue = state.health.color(),
        animationSpec = motionScheme.defaultEffectsSpec(),
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.textHorizontalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyguardStatusDot(
                color = dotColor,
            )
            Spacer(Modifier.width(12.dp))
            AnimatedContent(
                targetState = state.title,
                transitionSpec = {
                    fadeIn(motionScheme.defaultEffectsSpec()) togetherWith
                        fadeOut(motionScheme.fastEffectsSpec())
                },
            ) { title ->
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
            }
        }
        val text = listOfNotNull(
            state.text,
            nativeSyncPeersText(state.peersText, state.lastExchangeAt),
        )
        text.forEach { line ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
            )
        }
        Spacer(Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .width(160.dp),
        ) {
            NativeSyncProgress(
                syncing = state.syncing,
                color = state.health.color(),
            )
        }
    }
}

/**
 * The relay: its name, and the [status] and the [error] of the link's
 * connection to it, each only where the headline does not say it already.
 */
@Composable
private fun NativeAccountSyncRelay(
    relay: NativeAccountSyncState.Relay,
    status: String?,
    error: String?,
    onClick: () -> Unit,
) {
    FlatItemSimpleExpressive(
        elevation = 1.dp,
        leading = {
            Icon(
                imageVector = if (relay.health == KeyguardDevicesState.Health.ERROR) {
                    Icons.Outlined.CloudOff
                } else {
                    Icons.Outlined.Cloud
                },
                contentDescription = null,
            )
        },
        title = { Text(stringResource(Res.string.app_link_connection_title)) },
        text = {
            Column {
                Text(relay.name)
                if (status != null) Text(status)
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KeyguardStatusDot(color = relay.health.color())
                Spacer(Modifier.width(8.dp))
                ChevronIcon()
            }
        },
        onClick = onClick,
    )
}
