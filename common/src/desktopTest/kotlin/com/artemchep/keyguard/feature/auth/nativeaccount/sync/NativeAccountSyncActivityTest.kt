package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.LayoutDirection
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** What the activity of the sync screen says, next to the devices' own rows. */
class NativeAccountSyncActivityTest {
    private val title = listOf("ACTIVITY")
    private val mailbox = listOf("Last mailbox check", "Nothing new")
    private val idle = listOf("No pending changes")
    private val pixel = syncDevice("Pixel 9", statusText = "Never connected", changes = "12 changes")
    private val laptop = syncDevice("ThinkPad", statusText = "Never connected")

    @Test
    fun `it says that nothing waits only where nothing waits in either direction`() {
        assertEquals(listOf(title, idle), texts(syncState(listOf(laptop))))
        assertEquals(listOf(title, mailbox, idle), texts(syncState(listOf(laptop), mailbox = syncMailbox())))
        assertEquals(listOf(title, mailbox), texts(syncState(listOf(pixel, laptop), mailbox = syncMailbox())))
    }

    @Test
    fun `an empty inbox and outbox say nothing while the account needs data or is unreadable`() {
        val state = syncState(listOf(laptop), mailbox = syncMailbox())
        for (waits in listOf(DItemWaits.Waiting(1, false, true, false), DItemWaits.Checking, DItemWaits.Unavailable)) {
            assertEquals(listOf(title, mailbox), texts(state.copy(itemWaits = waits)))
        }
    }

    @Test
    fun `changes that wait for a device are left to its row, and what waits here is a queue`() {
        val queue = listOf(
            listOf("Waiting on this device"),
            listOf(syncWaiting.title, "2 changes\n${syncWaiting.text}"),
        )
        assertEquals(listOf(title) + queue, texts(syncState(listOf(pixel, laptop), listOf(syncWaiting))))
        assertEquals(listOf(title) + queue, texts(syncState(listOf(laptop), listOf(syncWaiting))))
    }

    @Test
    fun `all reasons are visible and read-only until the queue clears`() {
        val earlier = syncWaiting.copy(key = "earlier", title = "Waiting for earlier changes", text = "Needs an edit")
        val reasons = listOf(syncWaiting, earlier)
        val state = mutableStateOf(syncState(listOf(laptop), reasons))
        withScene({ Column { NativeAccountSyncActivity(state.value) } }, layoutDirection = LayoutDirection.Rtl) {
            for (reason in reasons) {
                val row = nodeWithText(reason.title)
                assertEquals(listOf(reason.title, reason.count, reason.text), row.texts().flatMap { it.lines() })
                assertFalse(SemanticsActions.OnClick in row.config)
                assertFalse(SemanticsActions.Expand in row.config)
                assertFalse(SemanticsActions.Collapse in row.config)
            }
            state.value = syncState(listOf(laptop))
            draw()
            assertNull(nodeWithTextOrNull("Waiting on this device"))
            reasons.forEach { assertNull(nodeWithTextOrNull(it.title)) }
            nodeWithText("No pending changes")
        }
    }

    @Test
    fun localReceiptTimesQualifyTheCountOnlyWhenKnownAndInThePast() {
        val now = Clock.System.now()
        val waiting = mutableStateOf(syncWaiting)
        withScene({ NativeWaitingReasonRow(waiting.value) }, layoutDirection = LayoutDirection.Rtl) {
            fun checkCount(
                count: String,
                age: Int,
                multiple: Boolean,
                expected: String,
            ) {
                waiting.value = syncWaiting.copy(
                    count = count,
                    receipt = NativeAccountSyncState.Receipt(now - age.minutes, multiple),
                )
                draw()
                val row = nodeWithText(syncWaiting.title)
                assertEquals(listOf(syncWaiting.title, expected, syncWaiting.text), row.texts().flatMap { it.lines() })
                assertFalse(SemanticsActions.OnClick in row.config)
            }
            checkCount("2 changes", 18, true, "2 changes · Oldest received 18m ago")
            checkCount("1 change", 6, false, "1 change · Received 6m ago")
            checkCount("1 change", 0, false, "1 change · Received just now")
            checkCount("2 changes", 0, true, "2 changes · Oldest received just now")
            checkCount("2 changes", -1, true, "2 changes")
        }
    }

    @Test
    fun `there is no heading with nothing under it`() {
        assertEquals(emptyList(), texts(syncState(listOf(pixel, laptop))))
    }

    @Test
    fun `a device that cannot sync keeps its history without claiming that nothing waits`() {
        val stopped = syncState(listOf(laptop), mailbox = syncMailbox()).copy(onSyncNow = null)
        assertEquals(listOf(title, mailbox), texts(stopped))
        assertEquals(emptyList(), texts(stopped.copy(mailbox = null)))
    }

    @Test
    fun `a failed check does not give an all clear`() {
        val failed = syncMailbox().copy(health = KeyguardDevicesState.Health.ERROR, title = "Check failed")
        val incomplete = failed.copy(health = KeyguardDevicesState.Health.NEUTRAL, title = "Not checked yet")
        assertEquals(
            listOf(title, listOf("Last mailbox check", "Not checked yet")),
            texts(syncState(listOf(laptop), mailbox = incomplete)),
        )
        assertEquals(
            listOf(title, listOf("Last mailbox check", "Check failed")),
            texts(syncState(listOf(laptop), mailbox = failed)),
        )
    }

    @Test
    fun aDeviceWarningSuppressesTheAllClearEvenWithAnEmptyQueue() {
        val healthy = syncState(listOf(laptop), mailbox = syncMailbox())
        val state = healthy.copy(route = healthy.route.copy(peersNeedAttention = true))
        assertEquals(listOf(title, mailbox), texts(state))
        assertEquals(emptyList(), texts(state.copy(mailbox = null)))
    }

    private fun texts(state: NativeAccountSyncState): List<List<String>> {
        var texts = emptyList<List<String>>()
        withScene({ Column { NativeAccountSyncActivity(state) } }) {
            texts = mergedNodes().map { it.texts() }.filter { it.isNotEmpty() }
        }
        return texts
    }
}
