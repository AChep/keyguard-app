package com.artemchep.keyguard.feature.applink

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ForwardToInbox
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DAppLinkSyncCategory
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.SwitchItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesLeaveItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesList
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesPairCard
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesRemovedNote
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStatusSkeleton
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultInbox
import com.artemchep.keyguard.feature.auth.nativeaccount.invitationSummary
import com.artemchep.keyguard.feature.auth.nativeaccount.linkedVaultOverview
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_link_device_text
import com.artemchep.keyguard.res.app_link_link_device_title
import com.artemchep.keyguard.res.app_link_other_devices_section_title
import com.artemchep.keyguard.res.app_link_premium_note
import com.artemchep.keyguard.res.app_link_sync_section_title
import com.artemchep.keyguard.res.pref_item_app_link_title
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.time.SharedRelativeTimeClock
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.stringResource

@Composable
fun AppLinkScreen() {
    val loadableState = produceAppLinkScreenState()
    val devices = if (loadableState.getOrNull()?.content == AppLinkState.Content.Linked) {
        produceAppLinkDevicesScreenState()
    } else {
        Loadable.Loading
    }
    AppLinkContent(
        loadableState = loadableState,
        devicesState = devices,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppLinkContent(
    loadableState: Loadable<AppLinkState>,
    devicesState: Loadable<KeyguardDevicesState>,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.pref_item_app_link_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        loadableState.fold(
            ifLoading = { KeyguardDevicesStatusSkeleton() },
            ifOk = { state ->
                when (val content = state.content) {
                    is AppLinkState.Content.Unlinked -> AppLinkUnlinked(
                        state = state,
                        content = content,
                    )

                    AppLinkState.Content.Linked -> devicesState.fold(
                        ifLoading = { KeyguardDevicesStatusSkeleton() },
                        ifOk = { devices ->
                            SharedRelativeTimeClock { AppLinkLinked(state, devices) }
                        },
                    )
                }
            },
        )
    }
}

/**
 * Not linked yet: what linking does and how to start, then this device and what it
 * syncs, which the user sets before the first pairing.
 */
@Composable
private fun AppLinkUnlinked(
    state: AppLinkState,
    content: AppLinkState.Content.Unlinked,
) {
    AppLinkUnlinkedHero()
    Spacer(Modifier.height(8.dp))
    if (state.premiumRequired) AppLinkPremiumNote()
    AppLinkPairActions(
        linkActions = content.linkActions,
    )
    Spacer(Modifier.height(8.dp))
    AppLinkThisDeviceSection(
        thisDevice = state.thisDevice,
        fingerprint = null,
    )
    AppLinkCategories(
        categories = state.categories,
    )
    AppLinkHowItWorks()
}

/** Linked: the devices, this one, what it syncs, and how to leave. */
@Composable
private fun AppLinkLinked(
    state: AppLinkState,
    devices: KeyguardDevicesState,
) {
    val thisDevice = devices.devices.firstOrNull { it.isThisDevice }
    val peers = devices.devices.filterNot { it.isThisDevice }
    KeyguardDevicesRemovedNote(state = devices)
    if (!devices.removed || peers.isNotEmpty()) {
        AppLinkLinkedHero(state.thisDevice, devices.header, peers, thisDevice?.details)
    }
    if (!devices.removed && state.premiumRequired) {
        Spacer(Modifier.height(8.dp))
        AppLinkPremiumNote()
    }
    val overview = if (devices.removed) null else linkedVaultOverview()
    val byId = overview?.peers.orEmpty().associateBy { it.route.to }
    val rows = peers.map { peer ->
        val readiness = byId[peer.id]?.invitationSummary()
        if (readiness == null) peer else peer.copy(invitationText = stringResource(readiness))
    }
    AppLinkOtherDevices(devices, rows)
    AppLinkThisDeviceSection(
        thisDevice = state.thisDevice,
        fingerprint = thisDevice?.fingerprint,
        onDetails = thisDevice?.details?.onClick,
        inbox = overview?.let { { LinkedVaultInbox(it) } },
    )
    AppLinkCategories(categories = state.categories)
    Section(divider = false)
    KeyguardDevicesLeaveItem(
        title = devices.texts.leaveTitle,
        text = devices.texts.leaveText,
        onClick = devices.onLeave,
    )
    AppLinkHowItWorks()
}

@Composable
private fun AppLinkOtherDevices(
    devices: KeyguardDevicesState,
    otherDevices: List<KeyguardDevicesState.Device>,
) {
    if (otherDevices.isEmpty()) {
        if (devices.addDeviceActions.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            AppLinkPairActions(linkActions = devices.addDeviceActions)
            Spacer(Modifier.height(8.dp))
        }
        return
    }
    Section(
        text = stringResource(Res.string.app_link_other_devices_section_title),
    )
    KeyguardDevicesList(
        devices = otherDevices,
        addDeviceTitle = devices.texts.addDeviceTitle.takeIf { devices.addDeviceActions.isNotEmpty() },
        addDeviceActions = devices.addDeviceActions,
    )
}

/**
 * Links a device: a popup asks which of the two devices shows the code; which of the two
 * admits the other one is not the user's choice.
 */
@Composable
private fun AppLinkPairActions(
    linkActions: List<ContextItem>,
) {
    KeyguardDevicesPairCard(
        modifier = Modifier.padding(horizontal = Dimens.horizontalPadding),
        icon = if (linkActions.isEmpty()) Icons.Outlined.Lock else Icons.Outlined.AddLink,
        title = stringResource(Res.string.app_link_link_device_title),
        text = stringResource(Res.string.app_link_link_device_text),
        actions = linkActions,
    )
}

@Composable
private fun AppLinkCategories(
    categories: List<AppLinkState.Category>,
) {
    Section(
        text = stringResource(Res.string.app_link_sync_section_title),
    )
    ItemGroup {
        categories.forEach { category ->
            item(category.category) {
                SwitchItem(
                    elevation = 1.dp,
                    leading = {
                        Icon(
                            imageVector = category.category.icon(),
                            contentDescription = null,
                        )
                    },
                    title = {
                        Text(
                            text = textResource(category.title),
                        )
                    },
                    checked = category.checked,
                    onCheckedChange = category.onCheckedChange,
                )
            }
        }
    }
}

@Composable
private fun AppLinkPremiumNote() {
    FlatSimpleNote(
        type = SimpleNote.Type.WARNING,
        text = stringResource(Res.string.app_link_premium_note),
    )
    Spacer(Modifier.height(8.dp))
}

private fun DAppLinkSyncCategory.icon() = when (this) {
    DAppLinkSyncCategory.EMAIL_FORWARDERS -> Icons.AutoMirrored.Outlined.ForwardToInbox
    DAppLinkSyncCategory.WORDLISTS -> Icons.Outlined.Book
    DAppLinkSyncCategory.URL_OVERRIDES -> Icons.Outlined.Link
    DAppLinkSyncCategory.URL_BLOCKS -> Icons.Outlined.Block
    DAppLinkSyncCategory.PRIVILEGED_APPS -> Icons.Outlined.Apps
    DAppLinkSyncCategory.WATCHTOWER_READ -> Icons.Outlined.Security
}

@Preview
@Composable
private fun AppLinkLoadingPreview() {
    WizardPreview {
        AppLinkContent(Loadable.Loading, Loadable.Loading)
    }
}
