package com.artemchep.keyguard.feature.auth

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.meshLook
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.syncstatus_header_title
import com.artemchep.keyguard.ui.animation.animateContentHeight
import com.artemchep.keyguard.ui.expandCollapse
import com.artemchep.keyguard.ui.tooltip.Tooltip
import org.jetbrains.compose.resources.stringResource

/** How much of its tone the card at the top of a screen takes. */
internal const val HERO_TINT = 0.52f

/** The card opens details. Its shortcut and recovery buttons handle their own clicks. */
@Composable
internal fun AccountSyncCard(
    health: KeyguardDevicesState.Health,
    title: String,
    subtitle: String?,
    onDetails: (() -> Unit)?,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    announceTitle: Boolean = true,
    path: @Composable (accent: Color) -> Unit,
    action: @Composable () -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val look = health.takeUnless { it == KeyguardDevicesState.Health.NEUTRAL }?.meshLook()
    val tone = look?.container ?: colors.primaryContainer
    val background by animateColorAsState(lerp(colors.surfaceContainerLow, tone, HERO_TINT))
    val details = stringResource(Res.string.syncstatus_header_title)
    FlatSurfaceExpressive(
        modifier = modifier,
        backgroundColor = background,
    ) {
        val click = if (onDetails != null) {
            Modifier
                .clickable(onClickLabel = details, role = Role.Button, onClick = onDetails)
                .semantics {
                    if (expanded != null) expandCollapse(expanded, onDetails)
                }
        } else {
            Modifier
        }
        Column(Modifier.fillMaxWidth().then(click).animateContentHeight()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
                ) {
                    path(look?.content ?: colors.primary)
                    SyncHeadline(title, subtitle, expanded, onDetails != null, announceTitle)
                }
                Box(Modifier.padding(end = 12.dp)) { action() }
            }
            if (footer != null) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    footer()
                }
            }
        }
    }
}

@Composable
private fun SyncHeadline(
    title: String,
    subtitle: String?,
    expanded: Boolean?,
    interactive: Boolean,
    announceTitle: Boolean,
) {
    Spacer(Modifier.height(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f, fill = false).semantics {
                if (announceTitle) liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.titleMedium.withContentDirection(),
        )
        if (interactive) {
            Icon(
                when (expanded) {
                    true -> Icons.Outlined.ExpandLess
                    false -> Icons.Outlined.ExpandMore
                    null -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (subtitle != null) {
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium.withContentDirection(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun AccountSyncDevice(platform: String) {
    Box(
        modifier = Modifier.size(28.dp).background(MaterialTheme.colorScheme.surface, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(keyguardPlatformIcon(platform), null, Modifier.size(18.dp))
    }
}

@Composable
internal fun AccountSyncButton(
    icon: ImageVector,
    label: String,
    onClick: (() -> Unit)?,
) {
    Tooltip(
        valueOrNull = label,
        tooltip = { Text(it) },
    ) {
        FilledTonalIconButton(
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary,
            ),
            enabled = onClick != null,
            onClick = { onClick?.invoke() },
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
            )
        }
    }
}
