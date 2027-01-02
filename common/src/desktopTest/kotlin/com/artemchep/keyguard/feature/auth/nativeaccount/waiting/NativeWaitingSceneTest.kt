@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncContent
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncState
import com.artemchep.keyguard.feature.home.vault.component.VaultViewActionItem
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeWaitingSceneTest {
    @Test
    fun `the waiting row opens before devices without duplicating the sync button`() {
        var clicks = 0
        val phone = syncDevice("Pixel 9", connected = true, statusText = "Connected now")
        val state = syncState(listOf(phone)).copy(
            title = "Waiting for changes",
            itemWaits = DItemWaits.Waiting(2, false, true, false),
            onShowWaiting = { clicks++ },
        )
        withScene({ NativeAccountSyncContent(Loadable.Ok(state)) }) {
            val row = nodeWithText("Items waiting")
            assertTrue("2 items" in row.texts())
            assertTrue(row.boundsInRoot.top < nodeWithText("OTHER DEVICES").boundsInRoot.top)
            assertNull(nodeWithTextOrNull("No pending changes"))
            assertTrue(row.config[SemanticsActions.OnClick].action!!())
            assertEquals(1, clicks)
        }
        val other = state.copy(itemWaits = DItemWaits.Waiting(0, true, false, true))
        withScene({ NativeAccountSyncContent(Loadable.Ok(other)) }) {
            assertNull(nodeWithTextOrNull("Items waiting"))
            assertTrue("How to finish syncing" in nodeWithText("Other changes pending").texts())
        }
    }

    @Test
    fun theRealListOpensAnItemAndStaysOpenWhenTheLastOneArrives() {
        var selected = false
        var attempts = 0
        val ready = NativeWaitingState.Ready(
            missing = persistentListOf(
                NativeWaitingState.Row("login", "Home Wi-Fi", "Household", DSecret.Type.Login) { selected = true },
            ),
            earlier = persistentListOf(NativeWaitingState.Row("note", "Ticket", null, DSecret.Type.SecureNote) {}),
            other = false,
            privateChanges = false,
            afterSync = false,
            onSyncNow = { attempts++ },
        )
        val state = mutableStateOf<NativeWaitingState>(ready)
        withScene({ NativeWaitingScreen(state.value) }) {
            val login = nodeWithText("Home Wi-Fi")
            assertTrue("Household" in login.texts())
            assertEquals(false, login.config.getOrNull(SemanticsProperties.Selected))
            assertTrue(login.boundsInRoot.top < nodeWithText("Ticket").boundsInRoot.top)
            repeat(5) { if ("Home Wi-Fi" !in focusedTexts()) press(Key.Tab) }
            assertTrue("Home Wi-Fi" in focusedTexts())
            press(Key.Enter)
            assertTrue(selected)
            assertTrue(nodeWithDescription("Sync now").config[SemanticsActions.OnClick].action!!())
            assertEquals(1, attempts)
            state.value = ready.copy(onSyncNow = null)
            advanceTimeBy(500)
            val busy = nodeWithDescription("Syncing")
            assertTrue(SemanticsProperties.Disabled in busy.config)
            assertNull(busy.config.getOrNull(SemanticsActions.OnClick))
            state.value = ready.copy(failure = SyncFailureCause.RELAY_NETWORK)
            advanceTimeBy(500)
            val failure = nodeWithText("Sync failed")
            assertTrue(failure.boundsInRoot.top < nodeWithText("Home Wi-Fi").boundsInRoot.top)
            assertEquals(LiveRegionMode.Polite, failure.config.getOrNull(SemanticsProperties.LiveRegion))
            assertNull(nodeWithTextOrNull("Some changes are still missing after syncing."))
            state.value = ready.copy(afterSync = true)
            advanceTimeBy(500)
            val guidance = nodeWithText("Some changes are still missing after syncing.")
            assertTrue(guidance.boundsInRoot.top < nodeWithText("Home Wi-Fi").boundsInRoot.top)
            assertNull(nodeWithTextOrNull("Sync failed"))
            state.value = NativeWaitingState.Empty
            advanceTimeBy(1_000)
            assertNull(nodeWithTextOrNull("Home Wi-Fi"))
            assertNoSyncAction()
            val empty = nodeWithText("No items waiting")
            assertEquals(LiveRegionMode.Polite, empty.config.getOrNull(SemanticsProperties.LiveRegion))
        }
    }

    @Test
    fun unnamedChangesUseTheWaitingHeadlineWithoutAnItemCount() {
        val ready = NativeWaitingState.Ready(
            missing = persistentListOf(),
            earlier = persistentListOf(),
            other = true,
            privateChanges = false,
            afterSync = false,
            onSyncNow = {},
        )
        withScene({ NativeWaitingScreen(ready) }) {
            nodeWithText("Waiting for changes")
            nodeWithText("Keyguard needs more information before it can show what changed.")
            assertNull(nodeWithTextOrNull("OTHER CHANGES PENDING"))
            assertNull(nodeWithTextOrNull("Items waiting"))
            assertNull(nodeWithTextOrNull("No items waiting"))
        }
        val mixed = ready.copy(
            earlier = persistentListOf(NativeWaitingState.Row("note", "Ticket", null, DSecret.Type.SecureNote) {}),
        )
        withScene({ NativeWaitingScreen(mixed) }) {
            nodeWithText("Items waiting")
            nodeWithText("OTHER CHANGES PENDING")
        }
    }

    @Test
    fun aReadErrorOffersALocalRetryAndNoSuccessOrStaleRows() {
        var retries = 0
        withScene({ NativeWaitingScreen(NativeWaitingState.Failed { retries++ }) }) {
            nodeWithText("Couldn’t check changes")
            assertNull(nodeWithTextOrNull("No items waiting"))
            assertNoSyncAction()
            assertTrue(nodeWithText("Retry").config[SemanticsActions.OnClick].action!!())
            assertEquals(1, retries)
        }
    }

    @Test
    fun aMissingFieldIsReadableAndHasNoActions() {
        val item = VaultViewItem.Action(
            id = "waiting.field.0",
            title = "Password",
            text = "Not received yet",
            enabled = true,
        )
        withScene({ VaultViewActionItem(item = item) }) {
            val node = nodeWithText("Password")
            assertTrue("Not received yet" in node.texts())
            assertNull(node.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(node.config.getOrNull(SemanticsActions.OnClick))
            assertNull(node.config.getOrNull(SemanticsActions.OnLongClick))
        }
    }

    private fun ImageComposeScene.assertNoSyncAction() {
        val descriptions = mergedNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        assertTrue("Sync now" !in descriptions && "Syncing" !in descriptions)
    }
}
