package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.util.flowOfTime
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountShowMore
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.nativeItemsLoading
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.keyguardsync.devices.DeviceDetailsSection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceIdentity
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardListScaffold
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.navigation.navigationNextEntryOrNull
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_sending_device_removal
import com.artemchep.keyguard.res.native_sending_empty
import com.artemchep.keyguard.res.native_sending_items
import com.artemchep.keyguard.res.native_sending_note
import com.artemchep.keyguard.res.native_sending_other
import com.artemchep.keyguard.res.native_sending_other_vault
import com.artemchep.keyguard.res.native_sync_sending_section_title
import com.artemchep.keyguard.res.native_sync_vault_changes
import com.artemchep.keyguard.res.native_transfer_failed
import com.artemchep.keyguard.res.native_transfer_limits
import com.artemchep.keyguard.res.native_transfer_reset
import com.artemchep.keyguard.res.native_transfer_unavailable
import com.artemchep.keyguard.res.native_transfer_usage
import com.artemchep.keyguard.res.show_more
import com.artemchep.keyguard.ui.icons.iconImageVector
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit
import kotlin.time.Instant

@Composable
internal fun NativeTransferScreen(
    kind: NativeTransferRoute.Kind,
    state: NativeTransferState,
) {
    val detail = if (LocalHasDetailPane.current) navigationNextEntryOrNull()?.route as? VaultViewRoute else null
    KeyguardListScaffold(kind.title) {
        when (state) {
            NativeTransferState.Loading -> when (kind) {
                NativeTransferRoute.Kind.Sending -> nativeItemsLoading()
                NativeTransferRoute.Kind.Limits -> item { NativeTransferLimitsLoading() }
            }

            NativeTransferState.Unavailable -> item { NativeAccountEmpty(Res.string.native_transfer_unavailable) }

            is NativeTransferState.Failed -> item {
                NativeAccountLoadError(Res.string.native_transfer_failed, state.retry)
            }

            is NativeTransferState.Sending -> sending(state, detail)

            is NativeTransferState.Limits -> item("limits") {
                var showUsed by rememberSaveable { mutableStateOf(false) }
                val now by remember { flowOfTime(DurationUnit.MINUTES) }.collectAsState(initial = Clock.System.now())
                NativeTransferLimits(state, now, showUsed) { showUsed = it }
            }
        }
    }
}

private val NativeTransferRoute.Kind.title: StringResource
    get() = when (this) {
        NativeTransferRoute.Kind.Sending -> Res.string.native_sync_sending_section_title
        NativeTransferRoute.Kind.Limits -> Res.string.native_transfer_limits
    }

private fun LazyListScope.sending(
    state: NativeTransferState.Sending,
    detail: VaultViewRoute?,
) {
    item("peer") {
        KeyguardDeviceIdentity(
            name = state.device,
            platform = state.platform,
            subtitle = state.subtitle,
            status = null,
            health = KeyguardDevicesState.Health.NEUTRAL,
        )
    }
    if (state.summary.count == 0) {
        item { NativeAccountEmpty(Res.string.native_sending_empty, largeArtwork = false) }
    } else {
        item("summary") { TransferCaption(state.summary.label()) }
        if (state.items.isNotEmpty() || state.otherCount > 0 || state.showMore != null) {
            item { DeviceDetailsSection(Res.string.native_sending_items) }
            itemGroup(state.items, key = { it.id }) { row ->
                val changes = changeCount(row.count)
                val label = row.collection?.let { stringResource(Res.string.generic_detail_pair, it, changes) }
                NativeTransferRow(
                    icon = row.type.iconImageVector(),
                    title = row.title,
                    detail = label ?: changes,
                    chosen = detail?.let { it.itemId == row.id && it.expectedCollectionId == row.collectionId },
                    onClick = row.open,
                )
            }
            if (state.otherCount > 0) {
                item("other") {
                    NativeTransferRow(
                        icon = Icons.Outlined.Upload,
                        title = stringResource(Res.string.native_sending_other),
                        detail = changeCount(state.otherCount),
                    )
                }
            }
            state.showMore?.let { more -> item("more") { NativeAccountShowMore(Res.string.show_more, more) } }
        }
        if (state.vault.isNotEmpty()) {
            item { DeviceDetailsSection(Res.string.native_sync_vault_changes) }
            itemGroup(state.vault) { row ->
                val other = row.label == Res.string.native_sending_other_vault
                NativeTransferRow(
                    icon = if (other) Icons.Outlined.Group else Icons.Outlined.LinkOff,
                    title = stringResource(row.label),
                    detail = changeCount(row.count),
                )
            }
        }
    }
    item { TransferNote(Res.string.native_sending_note) }
}

@Composable
private fun TransferCaption(text: String) {
    Text(
        text = text,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium.withContentDirection(),
    )
}

@Composable
internal fun TransferNote(label: StringResource) {
    Text(
        text = stringResource(label),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding, vertical = 14.dp),
        style = MaterialTheme.typography.bodySmall.withContentDirection(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Preview
@Composable
@Suppress("MagicNumber") // Sample queue age.
private fun NativeSendingPreview() {
    WizardPreview {
        NativeTransferScreen(
            kind = NativeTransferRoute.Kind.Sending,
            state = NativeTransferState.Sending(
                device = "Pixel 9",
                platform = "android",
                subtitle = "Ann · Android device",
                summary = NativeTransferState.Summary(4, Clock.System.now() - 12.minutes, includesRemoval = true),
                items = persistentListOf(
                    NativeTransferState.Item("a", "c", "Library card", DSecret.Type.Card, "Household", 2) {},
                    NativeTransferState.Item("b", "c", "Home Wi-Fi", DSecret.Type.Login, "Household", 1) {},
                ),
                otherCount = 0,
                vault = persistentListOf(NativeTransferState.VaultChange(Res.string.native_sending_device_removal, 1)),
                showMore = null,
            ),
        )
    }
}

@Preview
@Composable
private fun NativeLimitsPreview() = LimitsPreview(showUsed = false)

@Preview
@Composable
private fun NativeLimitsUsedPreview() = LimitsPreview(showUsed = true)

@Composable
@Suppress("MagicNumber") // Sample proportions of the daily allowance.
private fun LimitsPreview(showUsed: Boolean) {
    WizardPreview {
        val mib = 1_048_576L
        val reset = Instant.parse("2026-12-29T00:00:00Z")
        val state = NativeTransferState.Limits(
            title = stringResource(Res.string.native_transfer_usage, "Ann"),
            reset = stringResource(Res.string.native_transfer_reset, "2:00 AM", "Dec 29, 2026"),
            resetAt = reset,
            received = persistentListOf(
                NativeTransferState.Amount(IntakeKind.Statements, 320L * 1024L, mib),
                NativeTransferState.Amount(IntakeKind.Entries, 64 * mib, 64 * mib),
            ),
            sent = persistentListOf(
                NativeTransferState.Amount(IntakeKind.Answers, 10 * mib, 64 * mib),
                NativeTransferState.Amount(IntakeKind.BlobRanges, 192 * mib, 256 * mib),
            ),
        )
        KeyguardListScaffold(NativeTransferRoute.Kind.Limits.title) {
            item { NativeTransferLimits(state, reset - 820.minutes, showUsed) {} }
        }
    }
}
