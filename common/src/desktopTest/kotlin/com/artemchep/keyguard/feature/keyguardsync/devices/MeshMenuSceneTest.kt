@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.LayoutDirection
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncDevice
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.menuOption
import com.artemchep.keyguard.ui.mouseClick
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MeshMenuSceneTest {
    @Test
    fun aReadOnlyDeviceStillAnnouncesItsStatusAsEnabled() {
        val device = syncDevice("Laptop", statusText = "Syncing").device
        withScene({ KeyguardDeviceItem(device) }) {
            val row = nodeWithText("Laptop")
            assertFalse(SemanticsProperties.Disabled in row.config)
            assertFalse(SemanticsActions.OnClick in row.config)
        }
    }

    @Test
    fun rtlMenusFollowTheNodesDrawnOnTheCanvas() {
        val peers = listOf("Alpha", "Bravo", "Charlie").map { syncDevice(it).device }
        // Up to two peers share a line. With three peers, the second is at the lower right.
        listOf(1 to Offset(562f, 56f), 2 to Offset(598f, 56f), 3 to Offset(578f, 153f)).forEach { (count, point) ->
            withScene(
                content = { KeyguardDevicesMesh("Here", "android", emptyList(), peers.take(count)) },
                layoutDirection = LayoutDirection.Rtl,
            ) {
                mouseClick(point)
                advanceTimeBy(300)
                assertNotNull(menuOption(if (count == 1) "Alpha" else "Bravo"))
                assertNotNull(menuOption("12ab 34cd"))
            }
        }
    }

    @Test
    fun openMenuFollowsTheDeviceWhenPeersReorder() {
        var chosen: String? = null
        fun device(name: String) = KeyguardDevicesState.Device(
            id = name,
            label = name,
            platform = "macos",
            fingerprint = null,
            isThisDevice = false,
            addedText = null,
            health = KeyguardDevicesState.Health.OK,
            statusText = null,
            lastSeen = null,
            onRemove = null,
            dropdown = persistentListOf(
                FlatItemAction(title = TextHolder.Value("Select $name"), onClick = { chosen = name }),
                FlatItemAction(title = TextHolder.Value("Review $name"), onClick = {}),
            ),
        )
        val bravo = device("Bravo")
        val charlie = device("Charlie")
        var peers by mutableStateOf(listOf(bravo, charlie))
        withScene({ KeyguardDevicesMesh("Here", "android", emptyList(), peers) }) {
            // The mesh is decorative. Only its popup exposes semantics.
            mouseClick(Offset(302f, 56f))
            advanceTimeBy(300)
            assertNotNull(menuOption("Select Bravo"))
            peers = listOf(device("Alpha"), bravo, charlie)
            draw()
            assertNull(menuOption("Select Alpha"))
            clickMenuOption("Select Bravo")
            assertEquals("Bravo", chosen)
        }
    }
}
