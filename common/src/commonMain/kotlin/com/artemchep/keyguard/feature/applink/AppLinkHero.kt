package com.artemchep.keyguard.feature.applink

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesAloneHero
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesMesh
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStatus
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_hero_text
import com.artemchep.keyguard.res.app_link_hero_title
import com.artemchep.keyguard.res.native_devices_alone_title
import com.artemchep.keyguard.ui.FlatItemAction
import org.jetbrains.compose.resources.stringResource

/** This device, waiting for another one, and what linking devices does. */
@Composable
internal fun AppLinkUnlinkedHero() {
    KeyguardDevicesAloneHero(
        title = stringResource(Res.string.app_link_hero_title),
        text = stringResource(Res.string.app_link_hero_text),
    )
}

/** A relay failure takes precedence over the device count, which remains visible below it. */
@Composable
internal fun AppLinkLinkedHero(
    thisDevice: AppLinkState.ThisDevice,
    header: KeyguardDevicesState.Header,
    peers: List<KeyguardDevicesState.Device>,
    details: FlatItemAction?,
) {
    val count = header.upToDateText ?: stringResource(Res.string.native_devices_alone_title)
    val relay = header.relayText
    val failed = header.health == KeyguardDevicesState.Health.ERROR && relay != null
    KeyguardDevicesStatus(
        title = if (failed) relay else count,
        text = if (failed) count else relay,
        detail = header.storageText,
        health = header.health,
    ) {
        KeyguardDevicesMesh(
            thisLabel = thisDevice.label,
            thisPlatform = thisDevice.platform,
            thisDropdown = listOfNotNull(details) + thisDevice.dropdown,
            peers = peers,
        )
    }
}
