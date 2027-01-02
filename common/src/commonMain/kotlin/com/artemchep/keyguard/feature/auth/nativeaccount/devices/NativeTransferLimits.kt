package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.nativeStorageSize
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.grid.ItemGrid
import com.artemchep.keyguard.ui.skeleton.SkeletonSegmented
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.info
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant

@Composable
internal fun NativeTransferLimits(
    state: NativeTransferState.Limits,
    now: Instant,
    showUsed: Boolean,
    onShowUsedChange: (Boolean) -> Unit,
) {
    val time = state.timeFraction(now, showUsed)
    LimitsGrid {
        LimitsHeading(state)
        Box(contentAlignment = Alignment.Center) {
            LimitModeSelector(showUsed, onShowUsedChange)
        }
    }
    TransferTimeLegend(time, showUsed)
    LimitsGrid {
        DirectionCard(state.received, incoming = true, time = time, showUsed = showUsed)
        DirectionCard(state.sent, incoming = false, time = time, showUsed = showUsed)
    }
    TransferNote(Res.string.native_transfer_note)
}

@Composable
private fun LimitsGrid(content: @Composable () -> Unit) {
    // Two columns at 600 dp, including the gutters. ItemGrid also accounts for font scale.
    ItemGrid(minCellWidth = 278.dp, maxColumns = 2, spacing = 12.dp, content = content)
}

@Composable
private fun LimitsHeading(state: NativeTransferState.Limits) {
    Column(
        modifier = Modifier.padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = state.title,
            modifier = Modifier.fillMaxWidth().semantics { heading() },
            style = MaterialTheme.typography.titleMedium.withContentDirection(),
        )
        Row(
            modifier = Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Update,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = state.reset,
                style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LimitModeSelector(
    showUsed: Boolean,
    onShowUsedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.extraLarge)
            .selectableGroup(),
    ) {
        LimitModeOption(Res.string.native_transfer_show_remaining, !showUsed) { onShowUsedChange(false) }
        LimitModeOption(Res.string.native_transfer_show_used, showUsed) { onShowUsedChange(true) }
    }
}

@Composable
private fun RowScope.LimitModeOption(
    title: StringResource,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.extraLarge)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(4.dp)
            .background(if (selected) colors.primary else Color.Transparent, MaterialTheme.shapes.extraLarge)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(title),
            color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun LimitCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.extraLarge)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
private fun DirectionCard(
    amounts: ImmutableList<NativeTransferState.Amount>,
    incoming: Boolean,
    time: Double,
    showUsed: Boolean,
) {
    val accent = if (incoming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.info
    LimitCard {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (incoming) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                contentDescription = null,
                modifier = Modifier.background(accent.copy(alpha = 0.13f), CircleShape).padding(6.dp).size(20.dp),
                tint = accent,
            )
            Text(
                text = stringResource(
                    if (incoming) Res.string.native_transfer_received else Res.string.native_transfer_sent,
                ),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium.withContentDirection(),
            )
        }
        amounts.forEach { amount ->
            LimitRow(amount, accent, time, showUsed)
        }
    }
}

@Composable
private fun LimitRow(
    amount: NativeTransferState.Amount,
    accent: Color,
    time: Double,
    showUsed: Boolean,
) {
    val label = when (amount.kind) {
        IntakeKind.Statements -> Res.string.native_sync_vault_changes
        IntakeKind.Entries -> Res.string.native_transfer_entries
        IntakeKind.Answers -> Res.string.native_transfer_replies
        IntakeKind.BlobRanges -> Res.string.native_transfer_files
    }
    val color = if (amount.reached) MaterialTheme.colorScheme.error else accent
    val fraction = amount.fraction(showUsed)
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.padding(end = 8.dp)) {
                Text(stringResource(label), style = MaterialTheme.typography.titleSmall.withContentDirection())
                if (amount.limit > 0L) {
                    Text(
                        text = amount.label(showUsed),
                        style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (amount.limit > 0L) {
                Text(
                    text = transferPercent(fraction),
                    color = color,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.SemiBold,
                        textDirection = TextDirection.ContentOrLtr,
                    ),
                )
            }
        }
        if (amount.limit > 0L) {
            TransferMeter(fraction, time, color)
        }
        if (amount.reached) {
            LimitWarning(
                if (amount.limit == 0L) Res.string.native_transfer_no_allowance else Res.string.native_transfer_reached,
            )
        }
    }
}

@Composable
private fun NativeTransferState.Amount.label(showUsed: Boolean): String {
    val bytes = if (showUsed) used else remaining
    val total = nativeStorageSize(limit)
    val display = nativeStorageSize(bytes)
    // Don't make a partially used allowance look full. The other mode shows the small difference.
    return when {
        bytes > limit -> stringResource(Res.string.native_transfer_over, nativeStorageSize(bytes - limit), total)

        display == total && bytes < limit -> {
            val almost = if (showUsed) {
                Res.string.native_transfer_almost_used
            } else {
                Res.string.native_transfer_almost_remaining
            }
            stringResource(almost, total)
        }

        showUsed -> stringResource(Res.string.native_transfer_amount_used, display, total)

        else -> stringResource(Res.string.native_transfer_amount_remaining, display, total)
    }
}

@Composable
private fun LimitWarning(label: StringResource) {
    Row(
        modifier = Modifier.padding(top = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = MaterialTheme.colorScheme.error
        Icon(Icons.Outlined.ErrorOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = color)
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium.withContentDirection(), color = color)
    }
}

@Composable
internal fun NativeTransferLimitsLoading() {
    LimitsGrid {
        Column(Modifier.padding(horizontal = 8.dp)) {
            SkeletonText(Modifier.width(152.dp), style = MaterialTheme.typography.titleMedium)
            SkeletonText(Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
        }
        SkeletonSegmented(Modifier.fillMaxWidth())
    }
    SkeletonText(Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 12.dp).width(156.dp))
    LimitsGrid {
        repeat(2) {
            LimitCard {
                SkeletonText(Modifier.width(116.dp), style = MaterialTheme.typography.titleMedium)
                repeat(2) {
                    Column {
                        SkeletonText(Modifier.width(156.dp), style = MaterialTheme.typography.titleSmall)
                        SkeletonText(Modifier.width(120.dp), style = MaterialTheme.typography.bodyMedium)
                        SkeletonText(Modifier.padding(top = 8.dp).fillMaxWidth())
                    }
                }
            }
        }
    }
}
