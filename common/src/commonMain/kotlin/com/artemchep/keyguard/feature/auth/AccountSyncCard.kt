package com.artemchep.keyguard.feature.auth

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.syncstatus_header_title
import com.artemchep.keyguard.ui.tooltip.Tooltip
import org.jetbrains.compose.resources.stringResource

/** How much of its tone the card at the top of a screen takes. */
internal const val HERO_TINT = 0.52f

/** @param footer an action under the headline, where its name is too long for a place beside it. */
@Composable
internal fun AccountSyncCard(
    tone: Color,
    title: String,
    subtitle: String?,
    onDetails: (() -> Unit)?,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    path: @Composable () -> Unit,
    action: @Composable () -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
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
                    if (expanded != null) {
                        val toggle = {
                            onDetails()
                            true
                        }
                        if (expanded) collapse(action = toggle) else expand(action = toggle)
                    }
                }
        } else {
            Modifier
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .then(click)
                .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
        ) {
            val compact = maxWidth < 280.dp * LocalDensity.current.fontScale
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        path()
                        if (!compact) SyncHeadline(title, subtitle, expanded)
                    }
                    action()
                }
                if (compact) SyncHeadline(title, subtitle, expanded)
                if (footer != null) {
                    Spacer(Modifier.height(8.dp))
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
) {
    Spacer(Modifier.height(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge)
        if (expanded != null) {
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (subtitle != null) {
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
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
    onClick: () -> Unit,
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
            onClick = onClick,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
            )
        }
    }
}
