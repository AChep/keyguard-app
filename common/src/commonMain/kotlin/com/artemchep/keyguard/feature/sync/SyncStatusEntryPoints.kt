package com.artemchep.keyguard.feature.sync

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.sp
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.usecase.GetSyncStatus
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.AnimatedCounterBadge
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.SyncStatusMark
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

// The controls that show the sync status and open the sync status popup:
// the badge of the navigation rail. The pill at the top of phone layouts
// is in SyncStatusPill.kt.

@Composable
fun rememberSyncStatusState(): State<DSyncStatus> {
    val getSyncStatus = koinInject<GetSyncStatus>()
    return remember(getSyncStatus) {
        getSyncStatus()
    }.collectAsState(DSyncStatus(loading = true))
}

/**
 * The badge at the bottom of the navigation rail. Opens the popup as
 * a popover next to it.
 */
@Composable
fun SyncStatusRailBadge(
    status: DSyncStatus,
    modifier: Modifier = Modifier,
    hasPendingInvitations: Boolean = false,
) {
    val updatedController by rememberUpdatedState(LocalNavigationController.current)
    val anchorState = remember { mutableStateOf<IntRect?>(null) }
    val title = syncStatusShortTitle(status.state)
    // The count grows above the status mark as text scales up.
    val badgeHeight = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }
    val invitationHint = if (hasPendingInvitations) stringResource(Res.string.linked_vault_review_action) else null
    Column(
        modifier = modifier
            .width(80.dp)
            .heightIn(min = 80.dp)
            .padding(4.dp)
            .clip(MaterialTheme.shapes.medium)
            .captureAnchor(anchorState)
            .semantics {
                if (invitationHint != null) stateDescription = invitationHint
            }
            .clickable {
                openSyncStatus(
                    controller = updatedController,
                    presentation = SyncStatusRoute.Presentation.POPOVER,
                    anchor = anchorState.value,
                )
            }
            .padding(top = maxOf(12.dp, badgeHeight - 12.dp), bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BadgedBox(
            badge = {
                SyncStatusBadge(status, hasPendingInvitations)
            },
        ) {
            SyncStatusMark(
                status = status.state,
                size = 28.dp,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
        )
        val time = syncStatusShortTime(status)
        if (status.state == DSyncStatus.State.UP_TO_DATE && time != null) {
            Text(
                text = time,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                fontSize = 9.sp,
                maxLines = 1,
                color = LocalContentColor.current
                    .combineAlpha(DisabledEmphasisAlpha),
            )
        }
    }
}

/** The number of problems, or a dot if there are only suggestions. */
@Composable
private fun SyncStatusBadge(
    status: DSyncStatus,
    hasPendingInvitations: Boolean,
) {
    val suggestions = status.state == DSyncStatus.State.UP_TO_DATE && status.issues.isNotEmpty()
    if (status.problemCount == 0 && (hasPendingInvitations || suggestions)) {
        Badge(
            containerColor = MaterialTheme.colorScheme.primary,
        )
    } else {
        AnimatedCounterBadge(
            text = status.problemCount
                .takeIf { it > 0 }
                ?.toString(),
        )
    }
}

@Composable
internal fun syncStatusShortTitle(
    state: DSyncStatus.State,
): String = when (state) {
    DSyncStatus.State.UP_TO_DATE -> stringResource(Res.string.syncstatus_status_up_to_date)
    DSyncStatus.State.WAITING -> stringResource(Res.string.native_waiting_headline)
    DSyncStatus.State.DEVICE_ATTENTION -> stringResource(Res.string.syncstatus_needs_attention)
    DSyncStatus.State.CHECKING -> stringResource(Res.string.native_waiting_checking)
    DSyncStatus.State.UNAVAILABLE -> stringResource(Res.string.native_waiting_failed)
    DSyncStatus.State.SYNCING -> stringResource(Res.string.syncstatus_status_syncing)
    DSyncStatus.State.FAILED -> stringResource(Res.string.syncstatus_status_failed)
}

/** The time under the title of the badge, too narrow for more than "2m ago"; `null` for nothing. */
@Composable
private fun syncStatusShortTime(
    status: DSyncStatus,
): String? = when (val exchange = status.exchange) {
    null -> status.lastSyncTimestamp?.let { rememberLocalizedRelativeTime(it) }

    DSyncStatus.Exchange.Unknown,
    DSyncStatus.Exchange.Never,
    -> null

    DSyncStatus.Exchange.Connected -> stringResource(Res.string.relative_time_just_now_short)

    is DSyncStatus.Exchange.Met -> rememberLocalizedRelativeTime(exchange.at)
}

internal fun Modifier.captureAnchor(
    state: MutableState<IntRect?>,
) = onGloballyPositioned { coordinates ->
    state.value = coordinates.boundsInWindow().roundToIntRect()
}

internal fun openSyncStatus(
    controller: NavigationController,
    presentation: SyncStatusRoute.Presentation,
    anchor: IntRect?,
) {
    val route = SyncStatusRoute(
        args = SyncStatusRoute.Args(
            presentation = presentation,
            anchor = anchor,
        ),
    )
    val intent = NavigationIntent.NavigateToRoute(route)
    controller.queue(intent)
}
