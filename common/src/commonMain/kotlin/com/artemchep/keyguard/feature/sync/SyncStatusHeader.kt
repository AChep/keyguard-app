package com.artemchep.keyguard.feature.sync

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.SyncStatusMark
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private val HeaderMarkSize = 40.dp
private val HeaderMinHeight = 64.dp
private val HeaderHorizontalPadding = 24.dp
private val HeaderEndPadding = 12.dp
private val HeaderSpacing = 16.dp

@Composable
internal fun SyncStatusHeader(
    state: SyncStatusState,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = HeaderMinHeight)
                .padding(
                    start = HeaderHorizontalPadding,
                    end = HeaderEndPadding,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SyncStatusMark(
                status = state.status,
                size = HeaderMarkSize,
            )
            Spacer(
                modifier = Modifier
                    .width(HeaderSpacing),
            )
            SyncStatusHeaderText(
                modifier = Modifier
                    .weight(1f),
                state = state,
            )
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
            SyncStatusSyncButton(
                state = state,
            )
        }
        SyncStatusUploadProgress(
            modifier = Modifier
                .padding(
                    start = HeaderHorizontalPadding + HeaderMarkSize + HeaderSpacing,
                    end = HeaderHorizontalPadding,
                ),
            upload = state.upload,
        )
    }
}

@Composable
private fun SyncStatusHeaderText(
    state: SyncStatusState,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(vertical = 8.dp),
    ) {
        AnimatedContent(
            targetState = syncStatusShortTitle(state.status),
            transitionSpec = syncStatusFadeTransition(),
            label = "SyncStatusTitle",
        ) { title ->
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        Text(
            text = syncStatusSubtitle(state),
            style = MaterialTheme.typography.bodySmall.withContentDirection(),
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
        )
    }
}

/**
 * Syncs every account, or retries after a failure. It is disabled
 * while a sync runs, as the status mark already shows it.
 */
@Composable
private fun SyncStatusSyncButton(
    state: SyncStatusState,
) {
    val onSyncAll = state.onSyncAll
    val description = if (state.status == DSyncStatus.State.FAILED) {
        stringResource(Res.string.retry)
    } else {
        stringResource(Res.string.syncstatus_sync_now)
    }
    IconButton(
        onClick = {
            onSyncAll?.invoke()
        },
        enabled = onSyncAll != null,
    ) {
        Icon(
            imageVector = Icons.Outlined.Sync,
            contentDescription = description,
        )
    }
}

/**
 * The progress of the upload, while a sync uploads changes. The sync
 * posts no counts for the rest of its work, so there is nothing to show.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SyncStatusUploadProgress(
    upload: SyncStatusState.Upload?,
    modifier: Modifier = Modifier,
) {
    // Keeps the last upload on screen while the progress goes away.
    var lastUpload by remember { mutableStateOf(upload) }
    if (upload != null) {
        lastUpload = upload
    }
    val motionScheme = MaterialTheme.motionScheme
    AnimatedVisibility(
        modifier = modifier,
        visible = upload != null,
        enter = expandVertically(motionScheme.defaultSpatialSpec()) +
                fadeIn(motionScheme.defaultEffectsSpec()),
        exit = shrinkVertically(motionScheme.fastSpatialSpec()) +
                fadeOut(motionScheme.fastEffectsSpec()),
    ) {
        val current = lastUpload ?: return@AnimatedVisibility
        val progress by animateFloatAsState(
            targetValue = current.progress,
            animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
            label = "SyncStatusUploadProgress",
        )
        Row(
            modifier = Modifier
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LinearWavyProgressIndicator(
                modifier = Modifier
                    .weight(1f),
                progress = { progress },
            )
            Text(
                text = stringResource(
                    Res.string.syncstatus_upload_progress,
                    current.uploaded,
                    current.total,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
            )
        }
    }
}

@Composable
private fun <T> syncStatusFadeTransition(): AnimatedContentTransitionScope<T>.() -> ContentTransform {
    val effectsInSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val effectsOutSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    return {
        fadeIn(effectsInSpec) togetherWith fadeOut(effectsOutSpec)
    }
}

@Composable
private fun syncStatusSubtitle(
    state: SyncStatusState,
): String = when (state.status) {
    DSyncStatus.State.SYNCING -> if (state.syncingAccountCount > 0) {
        pluralStringResource(
            Res.plurals.syncstatus_syncing_accounts_plural,
            state.syncingAccountCount,
            state.syncingAccountCount,
        )
    } else {
        pluralStringResource(
            Res.plurals.syncstatus_pending_changes_plural,
            state.pendingCount,
            state.pendingCount,
        )
    }

    DSyncStatus.State.FAILED -> pluralStringResource(
        Res.plurals.syncstatus_problems_plural,
        state.problemCount,
        state.problemCount,
    )

    DSyncStatus.State.WAITING -> pluralStringResource(
        Res.plurals.native_waiting_accounts_plural,
        state.waitingAccountCount,
        state.waitingAccountCount,
    )

    DSyncStatus.State.DEVICE_ATTENTION -> pluralStringResource(
        Res.plurals.native_devices_count_plural,
        state.affectedDeviceCount,
        state.affectedDeviceCount,
    )

    DSyncStatus.State.CHECKING -> ""
    DSyncStatus.State.UNAVAILABLE -> stringResource(Res.string.native_waiting_failed_text)

    DSyncStatus.State.UP_TO_DATE -> syncStatusLastExchange(state)
}

@Composable
private fun syncStatusLastExchange(state: SyncStatusState): String = when (val exchange = state.exchange) {
    null -> {
        val timestamp = state.lastSyncTimestamp
        if (timestamp != null) {
            stringResource(
                Res.string.syncstatus_last_synced,
                rememberLocalizedRelativeTime(timestamp),
            )
        } else {
            stringResource(Res.string.syncstatus_never_synced)
        }
    }

    // An empty line, so the title does not move once it is known.
    DSyncStatus.Exchange.Unknown -> ""

    DSyncStatus.Exchange.Never -> stringResource(Res.string.syncstatus_never_synced)

    DSyncStatus.Exchange.Connected -> stringResource(Res.string.native_sync_last_exchange_just_now)

    is DSyncStatus.Exchange.Met -> rememberLocalizedRelativeTime(
        instant = exchange.at,
        format = Res.string.native_sync_last_exchange,
        justNow = Res.string.native_sync_last_exchange_just_now,
    )
}
