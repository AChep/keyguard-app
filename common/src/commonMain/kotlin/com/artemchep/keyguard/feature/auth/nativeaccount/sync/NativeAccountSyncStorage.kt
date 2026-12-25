package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.ui.KeyguardSegment
import com.artemchep.keyguard.ui.KeyguardSegmentedBar
import com.artemchep.keyguard.ui.KeyguardSegmentedBarCompact
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.warning

// What a native account takes on this device: the sync screen's section, and the bar the account's
// screen shows in its row.

/** What the account takes here: the total, its parts in a bar, and the files only on other devices. */
@Composable
internal fun NativeAccountSyncStorage(storage: NativeAccountSyncState.Storage) {
    FlatSurfaceExpressive(
        elevation = 1.dp,
        shapeState = ShapeState.ALL,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = Dimens.contentPadding,
                    vertical = 16.dp,
                ),
        ) {
            Text(
                text = storage.total,
                style = MaterialTheme.typography.headlineSmall,
            )
            Spacer(Modifier.height(12.dp))
            NativeStorageBar(
                segments = storage.segments,
            )
            val elsewhere = storage.elsewhere
            if (elsewhere != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = elsewhere,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalContentColor.current
                        .combineAlpha(MediumEmphasisAlpha),
                )
            }
        }
    }
}

/**
 * The bar of what a native account takes on this device, each part in its color: with its
 * legend, or [compact], for the end of a row.
 */
@Composable
internal fun NativeStorageBar(
    segments: List<NativeAccountSyncState.Segment>,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val parts = segments.map { segment ->
        KeyguardSegment(
            value = segment.bytes.toFloat(),
            color = segment.kind.color(),
            label = segment.label,
            valueText = segment.size,
        )
    }
    if (compact) {
        KeyguardSegmentedBarCompact(
            modifier = modifier,
            segments = parts,
        )
    } else {
        KeyguardSegmentedBar(
            modifier = modifier,
            segments = parts,
        )
    }
}

/** The items in the primary color, the files in the tertiary one, and what waits as a warning. */
@Composable
private fun NativeAccountSyncState.StorageKind.color(): Color = when (this) {
    NativeAccountSyncState.StorageKind.Items -> MaterialTheme.colorScheme.primary
    NativeAccountSyncState.StorageKind.Files -> MaterialTheme.colorScheme.tertiary
    NativeAccountSyncState.StorageKind.Waiting -> MaterialTheme.colorScheme.warning
}
