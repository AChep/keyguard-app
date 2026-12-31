@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairingMethodActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncDevice
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeAccountDevicesSceneTest {
    @Test
    fun deviceAndMenuHaveSeparateActions() {
        var opens = 0
        var removals = 0
        val device = syncDevice("Tablet").device.copy(
            invitationText = "Ready to receive vault invitations",
            details = FlatItemAction(title = TextHolder.Value("Details"), onClick = { opens++ }),
            dropdown = persistentListOf(
                FlatItemAction(title = TextHolder.Value("Remove"), onClick = { removals++ }),
            ),
        )
        withScene({ KeyguardDeviceItem(device) }) {
            nodeWithText("Ready to receive vault invitations")
            assertEquals("Device details", nodeWithText("Tablet").config[SemanticsActions.OnClick].label)
            clickText("Tablet")
            assertEquals(1, opens)
            assertEquals(0, removals)
            assertTrue(nodeWithDescription("Options").config[SemanticsActions.OnClick].action!!.invoke())
            advanceTimeBy(300)
            clickMenuOption("Remove")
            assertEquals(1, removals)
            assertEquals(1, opens)
        }
    }

    @Test
    fun `the add card and row stay in place and disabled while busy`() {
        val phone = syncDevice("Phone").device
        for (peers in listOf(persistentListOf(), persistentListOf(phone))) {
            var clicks = 0
            var busy by mutableStateOf(true)
            val state = devicesState(peers) { clicks++ }
            withScene({
                NativeAccountDevicesContent(Loadable.Ok(state.copy(busy = busy)))
            }) {
                val label = "Add this account to another device"
                if (peers.isEmpty()) {
                    nodeWithText("Add this vault to another device to keep both devices in sync.")
                    nodeWithText(
                        "Send an invitation to a linked device. " +
                            "You can accept it later, even when this device is offline.",
                    )
                }
                val button = nodeWithText(label)
                assertTrue(SemanticsProperties.Disabled in button.config)
                val top = button.boundsInRoot.top
                busy = false
                draw()
                assertEquals(top, nodeWithText(label).boundsInRoot.top)
                clickText(label)
                assertEquals(1, clicks)
            }
        }
    }

    @Test
    fun `without linked devices the add card and row ask at once who shows the code`() {
        val phone = syncDevice("Phone").device
        for (peers in listOf(persistentListOf(), persistentListOf(phone))) {
            val picked = mutableListOf<Boolean>()
            val add = NativeAddDevice(actions = pairingMethodActions { picked += it })
            var busy by mutableStateOf(false)
            val state = devicesState(peers) { error("There is no one to invite") }.copy(addDevice = add)
            withScene({
                NativeAccountDevicesContent(Loadable.Ok(state.copy(busy = busy)))
            }) {
                val label = "Add this account to another device"
                if (peers.isEmpty()) {
                    nodeWithText("Show a code here, or scan the code of the other device.")
                }
                for (method in listOf("Scan a code", "Show a code")) {
                    clickText(label)
                    advanceTimeBy(300)
                    clickMenuOption(method)
                    advanceTimeBy(300)
                }
                assertEquals(listOf(true, false), picked)
                busy = true
                draw()
                assertTrue(SemanticsProperties.Disabled in nodeWithText(label).config)
            }
        }
    }

    @Test
    fun `device names keep their distinguishing suffixes at double text size`() {
        val name = "Studio laptop number 11"
        val state = devicesState(persistentListOf(syncDevice(name).device)) {}
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.width(360.dp)) {
                    NativeAccountDevicesContent(Loadable.Ok(state))
                }
            }
        }) {
            assertWhole(textNode(name))
            nodeWithText("THIS DEVICE")
            assertNull(nodeWithTextOrNull("This device"))
        }
    }

    private fun devicesState(
        peers: ImmutableList<KeyguardDevicesState.Device>,
        onAddDevice: () -> Unit,
    ) = NativeAccountDevicesState(
        thisDevice = syncDevice("Laptop").device.copy(isThisDevice = true),
        peers = peers,
        removed = persistentListOf(),
        header = KeyguardDevicesState.Header(
            health = KeyguardDevicesState.Health.NEUTRAL,
            relayText = null,
            upToDate = 0,
            total = peers.size,
            upToDateText = "None connected",
            storageText = null,
        ),
        notes = persistentListOf(),
        addDevice = NativeAddDevice(onClick = onAddDevice),
        onRemoveThis = null,
        busy = false,
    )
}
