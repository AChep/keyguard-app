@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.applink

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncDevice
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_invitations_ready
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppLinkSceneTest {
    private var linked = false
    private var renamed = false
    private var relayOpened = false
    private val name = "Morgan’s MacBook Pro"
    private val state = AppLinkState(
        content = AppLinkState.Content.Linked,
        thisDevice = AppLinkState.ThisDevice(
            label = name,
            platform = "macos",
            relayText = "Keyguard relay",
            lanText = null,
            onRename = { renamed = true },
            onConnection = { relayOpened = true },
            dropdown = persistentListOf(),
        ),
        categories = persistentListOf(),
        premiumRequired = false,
    )
    private val devices = KeyguardDevicesState(
        header = KeyguardDevicesState.Header(
            health = KeyguardDevicesState.Health.OK,
            relayText = "Relay connected",
            upToDate = 1,
            total = 1,
            upToDateText = "One device up to date",
            storageText = "Storage on",
        ),
        removed = false,
        devices = persistentListOf(
            syncDevice(name).device.copy(isThisDevice = true, fingerprint = "0123 abcd"),
            syncDevice("Phone").device,
        ),
        addDeviceActions = persistentListOf(
            FlatItemAction(title = TextHolder.Value("Show a code"), onClick = { linked = true }),
        ),
        onLeave = {},
        texts = KeyguardDevicesState.Texts("Link another device", "Unlink", "Keep local data"),
    )

    @Test
    fun deviceNamesOpenDetailsAndThePencilStillRenames() {
        val opened = mutableListOf<String>()
        fun details(name: String) = FlatItemAction(
            title = TextHolder.Value("Device details"),
            onClick = { opened += name },
        )

        val linkedDevices = devices.copy(
            devices = persistentListOf(
                devices.devices.first().copy(details = details(name)),
                devices.devices.last().copy(details = details("Phone")),
            ),
        )
        withScene({ AppLinkContent(Loadable.Ok(state), Loadable.Ok(linkedDevices)) }) {
            assertEquals("Device details", nodeWithText(name).config[SemanticsActions.OnClick].label)
            clickText(name)
            clickText("Phone")
            assertEquals(listOf(name, "Phone"), opened)
            assertFalse(renamed)
            assertTrue(nodeWithDescription("Rename").config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(renamed)
            assertEquals(2, opened.size)
        }
    }

    @Test
    fun deviceDetailsOfferRetryOnlyWhenLoadingFailed() {
        var retries = 0
        withScene({ AppLinkDeviceDetailsContent(AppLinkDeviceDetailsState.Failed { retries++ }, null) }) {
            clickText("Retry")
            assertEquals(1, retries)
        }
        withScene({ AppLinkDeviceDetailsContent(AppLinkDeviceDetailsState.Unavailable, null) }) {
            nodeWithText("This device is no longer linked.")
            assertNull(nodeWithTextOrNull("Retry"))
            assertNull(nodeWithTextOrNull("Device ID"))
        }
    }

    @Test
    fun offlineDetailsShowReadinessAndSeparateCopyActions() {
        var copies = 0
        val content = AppLinkDeviceDetailsState.Content(
            deviceId = "f29344bb-bf21-4182-916e-66dc8f2f961c",
            name = "My Android phone with a long name",
            platform = "android",
            platformLabel = "Android device",
            isThisDevice = false,
            health = KeyguardDevicesState.Health.NEUTRAL,
            status = "No live connection",
            linkedTitle = "Linked by Laptop",
            linkedAt = "December 12, 2026",
            lastContact = "Never connected",
            fingerprint = "1234 5678 abcd ef00",
            copyFingerprint = { copies++ },
            copyId = { copies += 10 },
        )
        withScene({ AppLinkDeviceDetailsContent(content, Res.string.app_link_invitations_ready) }) {
            nodeWithText("No live connection")
            nodeWithText("Ready to receive")
            nodeWithText("Never connected")
            assertNull(nodeWithTextOrNull("Enable vault invitations"))
        }
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.width(360.dp)) {
                    AppLinkDeviceDetailsContent(content, Res.string.app_link_invitations_ready)
                }
            }
        }) {
            val list = mergedNodes().single { SemanticsActions.ScrollBy in it.config }
            val scroll = list.config[SemanticsActions.ScrollBy].action!!
            assertTrue(scroll(0f, 5_000f))
            advanceTimeBy(1_000)
            assertTrue(nodeWithText("Device fingerprint").boundsInRoot.height > 0f)
            assertTrue(nodeWithText("Device ID").boundsInRoot.height > 0f)
            clickText("Device fingerprint")
            assertEquals(1, copies)
            clickText("Device ID")
            assertEquals(11, copies)
        }
    }

    @Test
    fun `linking comes first and the device name and relay keep their own actions`() {
        withScene({ AppLinkContent(Loadable.Ok(state), Loadable.Ok(devices)) }) {
            val add = "Link another device"
            assertTrue(nodeWithText(add).boundsInRoot.top < nodeWithText("Phone").boundsInRoot.top)
            nodeWithText("0123 abcd")
            clickText(name)
            clickText("Relay server")
            assertTrue(renamed && relayOpened)
            clickText(add)
            advanceTimeBy(300)
            clickMenuOption("Show a code")
            assertTrue(linked)
        }
    }

    @Test
    fun `relay failure leads the status and large text keeps the complete device name`() {
        val failed = devices.copy(
            header = devices.header.copy(health = KeyguardDevicesState.Health.ERROR, relayText = "Relay offline"),
        )
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.width(360.dp)) {
                    AppLinkContent(Loadable.Ok(state), Loadable.Ok(failed))
                }
            }
        }) {
            assertTrue(SemanticsProperties.Heading in nodeWithText("Relay offline").config)
            nodeWithText("One device up to date")
            nodeWithText("Storage on")
            assertWhole(textNode(name))
        }
    }

    @Test
    fun `premium requirement disables pairing but keeps relay settings available`() {
        val gated = state.copy(
            content = AppLinkState.Content.Unlinked(persistentListOf()),
            premiumRequired = true,
        )
        withScene({ AppLinkContent(Loadable.Ok(gated), Loadable.Loading) }) {
            nodeWithText("To link devices, purchase Premium or self-host a relay server.")
            assertTrue(SemanticsProperties.Disabled in nodeWithText("Link a device").config)
            clickText("Relay server")
            assertTrue(relayOpened)
        }
    }

    @Test
    fun `only this device uses the pairing card and removal leaves no invitation`() {
        val alone = devices.copy(
            devices = persistentListOf(devices.devices.first()),
            header = devices.header.copy(total = 0, upToDate = 0, upToDateText = null),
        )
        withScene({ AppLinkContent(Loadable.Ok(state), Loadable.Ok(alone)) }) {
            nodeWithText("Only on this device")
            nodeWithText("Link a device")
            assertNull(nodeWithTextOrNull("OTHER DEVICES"))
        }
        val removed = alone.copy(removed = true, addDeviceActions = persistentListOf())
        withScene({ AppLinkContent(Loadable.Ok(state), Loadable.Ok(removed)) }) {
            nodeWithText("This device was removed. To reconnect, unlink this device, then link it again.")
            assertNull(nodeWithTextOrNull("Only on this device"))
            assertNull(nodeWithTextOrNull("Link a device"))
            nodeWithText("Unlink")
        }
    }
}
