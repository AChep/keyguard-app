@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Update
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.LayoutDirection
import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.copy.formatPercentage
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.nativeStorageSize
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncWaiting
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_device_versions
import com.artemchep.keyguard.res.native_sending_device_removal
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

class NativeTransferSceneTest {
    private fun details(
        path: DKeyguardTransport? = null,
        last: String? = null,
        waiting: List<NativeAccountSyncState.Waiting> = emptyList(),
        onShowLimits: (() -> Unit)? = {},
        notice: NativeDeviceDetailsState.Notice? = null,
        relayStorage: Boolean = true,
    ) = NativeDeviceDetailsState.Content(
        name = "Tablet",
        platform = "android",
        subtitle = "Ann",
        status = if (last == null && notice == null) "Connected now" else "No live connection",
        health = KeyguardDevicesState.Health.NEUTRAL,
        id = "0123456789abcdef".repeat(4),
        copyId = {},
        history = emptyList(),
        compatibility = emptyList(),
        connection = NativeDeviceDetailsState.Connection(
            lastContact = last,
            transport = path,
            summary = NativeTransferState.Summary(0, null, false),
            waiting = waiting,
            onShowSending = null,
            usage = "Daily usage for Ann",
            onShowLimits = onShowLimits,
            notice = notice,
            relayStorage = relayStorage,
        ),
    )

    @Test
    fun receivedChangesShowEveryReasonWithoutAnActionUntilTheQueueClears() {
        val earlier = syncWaiting.copy(key = "earlier", title = "Waiting for earlier changes", text = "Needs an edit")
        val reasons = listOf(syncWaiting, earlier)
        val state = mutableStateOf(details(waiting = reasons))
        withScene({ NativeDeviceDetailsContent(state.value) }, layoutDirection = LayoutDirection.Rtl) {
            nodeWithText("RECEIVED CHANGES")
            for (reason in reasons) {
                val row = nodeWithText(reason.title)
                assertEquals(listOf(reason.title, reason.count, reason.text), row.texts().flatMap { it.lines() })
                assertFalse(SemanticsActions.OnClick in row.config)
                assertFalse(SemanticsActions.Expand in row.config)
                assertFalse(SemanticsActions.Collapse in row.config)
            }
            state.value = details()
            advanceTimeBy(250)
            assertNull(nodeWithTextOrNull("RECEIVED CHANGES"))
            reasons.forEach { assertNull(nodeWithTextOrNull(it.title)) }
        }
    }

    @Test
    fun diagnosisIsOneReadOnlyRowAndDisappearsWhenThePeerRecovers() {
        val notice = NativeDeviceDetailsState.Notice(
            Icons.Outlined.Update,
            Res.string.native_device_versions,
            "Update both devices",
        )
        val state = mutableStateOf(details(notice = notice, relayStorage = false, onShowLimits = null))
        withScene({ NativeDeviceDetailsContent(state.value) }) {
            val row = nodeWithText("Sync versions didn’t match")
            assertTrue("Update both devices" in row.texts())
            assertFalse(SemanticsActions.OnClick in row.config)
            assertFalse(SemanticsActions.Expand in row.config)
            assertNull(nodeWithTextOrNull("Nothing queued to send"))
            assertNull(nodeWithTextOrNull("Transfer limits"))
            assertNull(nodeWithTextOrNull("Path unknown"))
            state.value = details(DKeyguardTransport.LAN)
            advanceTimeBy(250)
            assertNull(nodeWithTextOrNull("Sync versions didn’t match"))
            nodeWithText("Direct connection")
        }
    }

    @Test
    fun onlyTheCurrentPathIsVisibleAndAnEmptyQueueHasNoClickTarget() {
        var limits = 0
        val state = mutableStateOf(details(onShowLimits = { limits++ }))
        withScene({ NativeDeviceDetailsContent(state.value) }, layoutDirection = LayoutDirection.Rtl) {
            nodeWithText("Path unknown")
            val empty = nodeWithText("Nothing queued to send")
            assertNull(nodeWithTextOrNull("Waiting to send"))
            assertFalse(SemanticsActions.OnClick in empty.config)
            clickText("Transfer limits")
            assertEquals(1, limits)
            state.value = details(DKeyguardTransport.LAN)
            advanceTimeBy(250)
            assertNull(nodeWithTextOrNull("Path unknown"))
            assertTrue("Local network" in nodeWithText("Direct connection").texts())
            state.value = details(DKeyguardTransport.STUN)
            advanceTimeBy(250)
            assertNull(nodeWithTextOrNull("Local network"))
            nodeWithText("Direct connection")
            state.value = details(DKeyguardTransport.TURN)
            advanceTimeBy(250)
            nodeWithText("Via TURN")
            state.value = details(DKeyguardTransport.RELAY)
            advanceTimeBy(250)
            assertNull(nodeWithTextOrNull("Via TURN"))
            nodeWithText("Via relay")
            state.value = details(null, "Yesterday")
            advanceTimeBy(250)
            assertNull(nodeWithTextOrNull("Via relay"))
            assertNull(nodeWithTextOrNull("Path unknown"))
            assertTrue("Yesterday" in nodeWithText("Last contact").texts())
        }
    }

    @Test
    fun keyboardOpensOnlyAnItemAndDrainingTheQueueRemovesItsAction() {
        var opens = 0
        var retries = 0
        fun sending(empty: Boolean): NativeTransferState {
            val item = NativeTransferState.Item("a", "c", "Library card", DSecret.Type.Card, "Family", 2) { opens++ }
            val removal = NativeTransferState.VaultChange(Res.string.native_sending_device_removal, 1)
            return NativeTransferState.Sending(
                device = "Tablet",
                platform = "android",
                subtitle = "Ann",
                summary = NativeTransferState.Summary(if (empty) 0 else 4, null, !empty),
                items = if (empty) persistentListOf() else persistentListOf(item),
                otherCount = if (empty) 0 else 1,
                vault = if (empty) persistentListOf() else persistentListOf(removal),
                showMore = null,
            )
        }
        val state = mutableStateOf(sending(false))
        withScene({ NativeTransferScreen(NativeTransferRoute.Kind.Sending, state.value) }) {
            assertTrue("Family · 2 changes" in nodeWithText("Library card").texts())
            assertFalse(SemanticsActions.OnClick in nodeWithText("Other changes").config)
            assertFalse(SemanticsActions.OnClick in nodeWithText("Device removal").config)
            repeat(6) { if ("Library card" !in focusedTexts()) press(Key.Tab) }
            press(Key.Enter)
            assertEquals(1, opens)
            state.value = sending(true)
            advanceTimeBy(300)
            assertNull(nodeWithTextOrNull("Library card"))
            nodeWithText("Nothing queued to send")
            nodeWithText("A change can leave this list before the other device applies it.")
            state.value = NativeTransferState.Failed { retries++ }
            advanceTimeBy(300)
            clickText("Retry")
            assertEquals(1, retries)
        }
    }

    @Test
    fun switchingModeChangesTheTimeMarkAndAllFourIndependentLimits() {
        val reset = Clock.System.now() + 18.hours
        val state = mutableStateOf<NativeTransferState>(
            NativeTransferState.Limits(
                title = "Daily usage for Ann",
                reset = "Tomorrow at 02:00",
                resetAt = reset,
                received = persistentListOf(
                    NativeTransferState.Amount(IntakeKind.Statements, 25, 100),
                    NativeTransferState.Amount(IntakeKind.Entries, 64, 64),
                ),
                sent = persistentListOf(
                    NativeTransferState.Amount(IntakeKind.Answers, 0, 64),
                    NativeTransferState.Amount(IntakeKind.BlobRanges, 192, 256),
                ),
            ),
        )
        withScene({ NativeTransferScreen(NativeTransferRoute.Kind.Limits, state.value) }) {
            fun checkAmount(
                title: String,
                value: Long,
                limit: Long,
                percent: Int,
                unit: String,
            ) {
                val amount = "${nativeStorageSize(value)} of ${nativeStorageSize(limit)} $unit"
                val expected = buildList {
                    add(title)
                    add(amount)
                    add(formatPercentage(percent))
                    if (title == "Item changes and files") add("Daily limit reached")
                }
                val node = nodeWithText(title)
                assertEquals(expected, node.texts())
                assertFalse(SemanticsActions.OnClick in node.config)
            }
            assertTrue(nodeWithText("Remaining").config[SemanticsProperties.Selected])
            nodeWithText("Time until reset · ${formatPercentage(75)}")
            checkAmount("Vault changes", 75, 100, 75, "left")
            checkAmount("Item changes and files", 0, 64, 0, "left")
            checkAmount("Replies", 64, 64, 100, "left")
            checkAmount("File data", 64, 256, 25, "left")
            clickText("Used")
            advanceTimeBy(300)
            assertTrue(nodeWithText("Used").config[SemanticsProperties.Selected])
            assertFalse(nodeWithText("Remaining").config[SemanticsProperties.Selected])
            nodeWithText("Time since reset · ${formatPercentage(25)}")
            checkAmount("Vault changes", 25, 100, 25, "used")
            checkAmount("Item changes and files", 64, 64, 100, "used")
            checkAmount("Replies", 0, 64, 0, "used")
            checkAmount("File data", 192, 256, 75, "used")
            state.value = NativeTransferState.Unavailable
            advanceTimeBy(300)
            assertNull(nodeWithTextOrNull("Daily usage for Ann"))
            assertNull(nodeWithTextOrNull("Daily limit reached"))
            assertNull(nodeWithTextOrNull("Used"))
        }
    }

    @Test
    fun aByteEitherSideOfTheLimitAndZeroCapacityAreDistinctInBothModes() {
        val mib = 1_048_576L
        val state = NativeTransferState.Limits(
            title = "Your daily usage",
            reset = "Tomorrow at 02:00",
            resetAt = Clock.System.now() + 12.hours,
            received = persistentListOf(
                NativeTransferState.Amount(IntakeKind.Statements, 1, mib),
                NativeTransferState.Amount(IntakeKind.Entries, mib - 1, mib),
            ),
            sent = persistentListOf(
                NativeTransferState.Amount(IntakeKind.Answers, 0, 0),
                NativeTransferState.Amount(IntakeKind.BlobRanges, 90, 80),
            ),
        )
        val small = "<${formatPercentage(1)}"
        val large = ">${formatPercentage(99)}"
        withScene(
            content = { NativeTransferScreen(NativeTransferRoute.Kind.Limits, state) },
            layoutDirection = LayoutDirection.Rtl,
        ) {
            val one = nativeStorageSize(1)
            val total = nativeStorageSize(mib)
            val cap = nativeStorageSize(80)
            assertEquals(listOf("Replies", "No daily allowance"), nodeWithText("Replies").texts())
            assertEquals(listOf("Vault changes", "Almost $total left", large), nodeWithText("Vault changes").texts())
            assertEquals(
                listOf("Item changes and files", "$one of $total left", small),
                nodeWithText("Item changes and files").texts(),
            )
            assertTrue(
                "${nativeStorageSize(0)} of $cap left" in nodeWithText("Daily limit reached").texts(),
            )
            repeat(6) { if ("Used" !in focusedTexts()) press(Key.Tab) }
            press(Key.Enter)
            advanceTimeBy(300)
            assertTrue(nodeWithText("Used").config[SemanticsProperties.Selected])
            assertEquals(listOf("Vault changes", "$one of $total used", small), nodeWithText("Vault changes").texts())
            assertEquals(
                listOf("Item changes and files", "Almost $total used", large),
                nodeWithText("Item changes and files").texts(),
            )
            assertTrue(
                "${nativeStorageSize(10)} over the $cap limit" in nodeWithText("Daily limit reached").texts(),
            )
            clickText("Remaining")
            advanceTimeBy(300)
            assertTrue(nodeWithText("Remaining").config[SemanticsProperties.Selected])
        }
    }
}
