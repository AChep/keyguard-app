@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.AccountSyncButton
import com.artemchep.keyguard.feature.auth.AccountSyncCard
import com.artemchep.keyguard.feature.auth.AccountSyncDevice
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeActionMenu
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStack
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.color
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_sync_add_device
import com.artemchep.keyguard.res.native_sync_last_exchange
import com.artemchep.keyguard.res.native_sync_last_exchange_just_now
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.ui.icons.SyncIcon
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

/** Show the connection and a single shortcut. The rest of the card opens sync details. */
@Composable
internal fun NativeVaultHero(
    state: NativeVaultHeroState,
    modifier: Modifier = Modifier,
) {
    val subtitle = when (state.health) {
        KeyguardDevicesState.Health.OK,
        KeyguardDevicesState.Health.WARNING,
        -> nativeSyncPeersText(state.peersText, state.lastExchangeAt) ?: state.text

        else -> state.text
    }
    AccountSyncCard(
        modifier = modifier,
        health = if (state.syncing) KeyguardDevicesState.Health.NEUTRAL else state.health,
        title = state.title,
        subtitle = subtitle,
        onDetails = state.onDetails,
        path = { accent -> SyncPath(state, accent) },
        action = { SyncAction(state) },
    )
}

/** A session with a peer and a working relay are independent. Only draw a solid link for each live hop. */
@Composable
private fun SyncPath(
    state: NativeVaultHeroState,
    accent: Color,
) {
    val route = state.route
    Row(
        modifier = Modifier.clearAndSetSemantics { },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountSyncDevice(route.thisPlatform)
        SyncLink(route.relayHealth)
        if (state.syncing) {
            SyncIcon(rotating = rememberMotionEnabled())
        } else {
            Icon(state.icon, contentDescription = null, tint = accent)
        }
        if (route.peerPlatforms.isNotEmpty()) {
            SyncLink(route.peersHealth, route.peerAccent)
            KeyguardDevicesStack(
                platforms = route.peerPlatforms,
                connected = route.peersHealth == KeyguardDevicesState.Health.OK,
            )
        }
    }
}

@Composable
private fun SyncLink(
    health: KeyguardDevicesState.Health,
    accent: KeyguardDevicesState.Health = health,
) {
    val color = accent.color()
    Canvas(Modifier.padding(horizontal = 4.dp).size(width = 22.dp, height = 2.dp)) {
        val dash = 3.dp.toPx()
        drawLine(
            color = color,
            start = Offset(0f, center.y),
            end = Offset(size.width, center.y),
            strokeWidth = 1.5.dp.toPx(),
            pathEffect = if (health == KeyguardDevicesState.Health.OK) {
                null
            } else {
                PathEffect.dashPathEffect(
                    floatArrayOf(dash, dash),
                )
            },
        )
    }
}

@Composable
private fun SyncAction(state: NativeVaultHeroState) {
    val add = state.addDevice
    if (add != null) {
        NativeActionMenu(add.onClick, add.actions) { onClick ->
            AccountSyncButton(
                icon = Icons.Outlined.Add,
                label = stringResource(Res.string.native_sync_add_device),
                onClick = onClick,
            )
        }
    } else if (state.onSyncNow != null || state.syncing) {
        AccountSyncButton(
            icon = Icons.Outlined.Sync,
            label = stringResource(Res.string.syncstatus_sync_now),
            onClick = state.onSyncNow,
        )
    }
}

/** How this device reaches the others: [peersText], else the time since it last exchanged with one. */
@Composable
internal fun nativeSyncPeersText(
    peersText: String?,
    lastExchangeAt: Instant?,
): String? = peersText
    ?: lastExchangeAt?.let { at ->
        rememberLocalizedRelativeTime(
            instant = at,
            format = Res.string.native_sync_last_exchange,
            justNow = Res.string.native_sync_last_exchange_just_now,
        )
    }
