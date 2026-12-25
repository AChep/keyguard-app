@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStack
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.color
import com.artemchep.keyguard.feature.keyguardsync.devices.meshLook
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_sync_add_device
import com.artemchep.keyguard.res.native_sync_last_exchange
import com.artemchep.keyguard.res.native_sync_last_exchange_just_now
import com.artemchep.keyguard.res.syncstatus_sync_now
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.SyncIcon
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

private const val HERO_TRACK_ALPHA = 0.24f

/** Show the connection and a single shortcut. The rest of the card opens sync details. */
@Composable
internal fun NativeVaultHero(
    state: NativeVaultHeroState,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val tone = when {
        state.syncing || state.health == KeyguardDevicesState.Health.NEUTRAL -> colors.primaryContainer
        else -> state.health.meshLook().container
    }
    val subtitle = when (state.health) {
        KeyguardDevicesState.Health.OK,
        KeyguardDevicesState.Health.WARNING,
        -> nativeSyncPeersText(state.peersText, state.lastExchangeAt) ?: state.text

        else -> state.text
    }
    AccountSyncCard(
        modifier = modifier,
        tone = tone,
        title = state.title,
        subtitle = subtitle,
        onDetails = state.onDetails,
        path = { SyncPath(state) },
        action = { SyncAction(state) },
    )
}

/** A session with a peer and a working relay are independent. Only draw a solid link for each live hop. */
@Composable
private fun SyncPath(state: NativeVaultHeroState) {
    val route = state.route
    val colors = MaterialTheme.colorScheme
    val accent = if (state.syncing || state.health == KeyguardDevicesState.Health.NEUTRAL) {
        colors.primary
    } else {
        state.health.meshLook().content
    }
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
            SyncLink(route.peersHealth)
            KeyguardDevicesStack(
                platforms = route.peerPlatforms,
                connected = route.peersHealth == KeyguardDevicesState.Health.OK,
            )
        }
    }
}

@Composable
private fun SyncLink(health: KeyguardDevicesState.Health) {
    val color = health.color()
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
    val onClick = state.onAddDevice ?: state.onSyncNow
    if (onClick == null) {
        ChevronIcon()
        return
    }
    val add = state.onAddDevice != null
    val label = stringResource(if (add) Res.string.native_sync_add_device else Res.string.syncstatus_sync_now)
    AccountSyncButton(
        icon = if (add) Icons.Outlined.Add else Icons.Outlined.Sync,
        label = label,
        onClick = onClick,
    )
}

/** The wave of a sync that runs, in the [color] of the headline; none while nothing may move. */
@Composable
internal fun ColumnScope.NativeSyncProgress(
    syncing: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val motionEnabled = rememberMotionEnabled()
    AnimatedVisibility(
        modifier = modifier,
        visible = syncing && motionEnabled,
    ) {
        LinearWavyProgressIndicator(
            modifier = Modifier
                .fillMaxWidth(),
            color = color,
            trackColor = color.combineAlpha(HERO_TRACK_ALPHA),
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
