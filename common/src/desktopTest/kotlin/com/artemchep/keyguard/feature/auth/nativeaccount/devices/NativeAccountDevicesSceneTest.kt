@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsProperties
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncDevice
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_private_vault
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeAccountDevicesSceneTest {
    @Test
    fun `the add card and row stay in place and disabled while busy`() {
        val phone = syncDevice("Phone").device
        for (peers in listOf(persistentListOf(), persistentListOf(phone))) {
            var clicks = 0
            var busy by mutableStateOf(true)
            val state = NativeAccountDevicesState(
                thisDevice = syncDevice("Laptop").device.copy(isThisDevice = true),
                peers = peers,
                removed = persistentListOf(),
                header = KeyguardDevicesState.Header(
                    health = KeyguardDevicesState.Health.NEUTRAL,
                    relayText = null,
                    upToDate = 0,
                    total = peers.size,
                    upToDateText = null,
                    storageText = null,
                ),
                notes = persistentListOf(),
                onAddDevice = { clicks++ },
                onRemoveThis = null,
                busy = true,
                vaultLabel = Res.string.account_private_vault,
            )
            withScene({
                NativeAccountDevicesContent(Loadable.Ok(state.copy(busy = busy)))
            }) {
                val label = "Add this account to another device"
                if (peers.isEmpty()) nodeWithText("Add this vault to another device to keep both devices in sync.")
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
}
