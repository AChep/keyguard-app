// The list of a vault's other devices in the sync status popup, and the row that opens it.
package com.artemchep.keyguard.feature.sync

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncDeviceContent
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.platform.LocalAnimationFactor
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.filter_collapse_named_action
import com.artemchep.keyguard.res.filter_expand_named_action
import com.artemchep.keyguard.res.native_collections_show_all
import com.artemchep.keyguard.ui.EndOrBelowLayout
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.focus.rememberTrailingFocusLink
import com.artemchep.keyguard.ui.icons.DropdownIcon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import kotlinx.coroutines.flow.transformWhile
import org.jetbrains.compose.resources.stringResource

private val ArrowSize = 48.dp

// Around the icon of the arrow.
private val ArrowPadding = 12.dp

// Of the row above the devices.
private val LeadingIconSize = 24.dp
private val LeadingSpacing = 16.dp

private val DeviceIconSize = 18.dp
private val DeviceIconSpacing = 12.dp

/**
 * The row of the [account] with the list of its devices, those of [native], under it in the same
 * card. The arrow at the end of the row opens and closes the list, the rest opens the account.
 */
@Composable
internal fun SyncStatusExpandableAccountItem(
    account: SyncStatusState.Account,
    native: SyncStatusState.Native,
    expanded: Boolean,
    onToggle: () -> Unit,
    onMove: (moving: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    // The search for the next focus does not find the arrow inside of the row.
    val focusLink = rememberTrailingFocusLink(enabled = true)
    FlatItemLayoutExpressive(
        modifier = modifier
            .bringIntoViewRequester(bringIntoViewRequester),
        // The arrow is higher than two lines of text. Less padding around
        // it, and more around the text, keep the row as high as the others.
        contentPadding = PaddingValues(
            start = Dimens.contentPadding,
            end = (Dimens.contentPadding - ArrowPadding).coerceAtLeast(0.dp),
            top = 8.dp,
            bottom = 8.dp,
        ),
        leading = {
            SyncStatusAccountIcon(account)
        },
        leadingSpacing = LeadingSpacing,
        content = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EndOrBelowLayout(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 2.dp),
                    end = {
                        SyncStatusAccountStatus(account)
                    },
                    keepWords = true,
                ) {
                    // The arrow takes some of the width: with a line more
                    // it cuts nothing that fits without it.
                    SyncStatusAccountText(account, extraLines = 1)
                }
                SyncStatusExpandButton(
                    modifier = focusLink.button,
                    title = account.title,
                    expanded = expanded,
                    onClick = onToggle,
                )
            }
        },
        footer = {
            SyncStatusDevices(
                native = native,
                expanded = expanded,
                requester = bringIntoViewRequester,
                onMove = onMove,
            )
        },
        onClick = account.onClick,
        rowModifier = focusLink.row,
    )
}

@Composable
private fun SyncStatusExpandButton(
    title: String,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(
        if (expanded) {
            Res.string.filter_collapse_named_action
        } else {
            Res.string.filter_expand_named_action
        },
        title,
    )
    IconButton(
        modifier = modifier
            .size(ArrowSize)
            .semantics {
                contentDescription = description
                val toggle = {
                    onClick()
                    true
                }
                if (expanded) collapse(action = toggle) else expand(action = toggle)
            },
        onClick = onClick,
    ) {
        DropdownIcon(expanded = expanded)
    }
}

/** @param requester shows the whole row as the list opens, but not where it was open from the start. */
@Composable
private fun SyncStatusDevices(
    native: SyncStatusState.Native,
    expanded: Boolean,
    requester: BringIntoViewRequester,
    onMove: (moving: Boolean) -> Unit,
) {
    val visibility = updateTransition(expanded)
    if (visibility.currentState != visibility.targetState) {
        val updatedOnMove by rememberUpdatedState(onMove)
        DisposableEffect(Unit) {
            updatedOnMove(true)
            onDispose { updatedOnMove(false) }
        }
    }
    val motionScheme = MaterialTheme.motionScheme
    val animate = LocalAnimationFactor > 0f
    val heightState = remember { mutableIntStateOf(0) }
    visibility.AnimatedVisibility(
        modifier = Modifier
            .onSizeChanged { heightState.intValue = it.height },
        visible = { it },
        enter = if (animate) {
            expandVertically(motionScheme.defaultSpatialSpec(), expandFrom = Alignment.Top) +
                fadeIn(motionScheme.defaultEffectsSpec())
        } else {
            EnterTransition.None
        },
        exit = if (animate) {
            shrinkVertically(motionScheme.fastSpatialSpec(), shrinkTowards = Alignment.Top) +
                fadeOut(motionScheme.fastEffectsSpec())
        } else {
            ExitTransition.None
        },
    ) {
        // A row that scrolls back with its list open must not move the scroll.
        val opens = remember { transition.currentState != EnterExitState.Visible }
        if (opens) {
            LaunchedEffect(requester) {
                snapshotFlow { heightState.intValue to transition.currentState }
                    .transformWhile { (_, state) ->
                        emit(Unit)
                        state != EnterExitState.Visible
                    }
                    .collect { requester.bringIntoView() }
            }
        }
        SyncStatusDeviceList(
            native = native,
        )
    }
}

@Composable
private fun SyncStatusDeviceList(native: SyncStatusState.Native) {
    // In line with the title of the row.
    val start = Dimens.contentPadding + LeadingIconSize + LeadingSpacing
    Column {
        native.devices.forEach { device ->
            key(device.device.id) {
                SyncStatusDeviceItem(
                    modifier = Modifier
                        .padding(
                            start = start,
                            end = Dimens.contentPadding,
                        ),
                    device = device,
                )
            }
        }
        val onShowAll = native.onShowAll
        if (onShowAll != null) {
            TextButton(
                modifier = Modifier
                    // Its text is in line with the names of the devices.
                    .padding(start = start + DeviceIconSize + DeviceIconSpacing - 12.dp),
                onClick = onShowAll,
            ) {
                Text(stringResource(Res.string.native_collections_show_all))
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** The [device], and at the end how much waits for it, or whether it is connected. */
@Composable
private fun SyncStatusDeviceItem(
    device: NativeSyncDevice,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val secondaryColor = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha)
        Icon(
            modifier = Modifier
                .size(DeviceIconSize),
            imageVector = keyguardPlatformIcon(device.device.platform),
            contentDescription = null,
            tint = secondaryColor,
        )
        Spacer(Modifier.width(DeviceIconSpacing))
        NativeSyncDeviceContent(
            modifier = Modifier.weight(1f),
            device = device,
            compact = true,
        )
    }
}
