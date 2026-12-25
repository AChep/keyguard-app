package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.foundation.layout.Column
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals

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
    fun `changes that wait for a device are left to its row, and what waits here is a queue`() {
        val queue = listOf(
            listOf("Waiting on this device"),
            listOf(syncWaiting.title, syncWaiting.text, "2 changes"),
        )
        assertEquals(listOf(title) + queue, texts(syncState(listOf(pixel, laptop), listOf(syncWaiting))))
        assertEquals(listOf(title) + queue, texts(syncState(listOf(laptop), listOf(syncWaiting))))
    }

    @Test
    fun `there is no heading with nothing under it`() {
        assertEquals(emptyList(), texts(syncState(listOf(pixel, laptop))))
    }

    private fun texts(state: NativeAccountSyncState): List<List<String>> {
        var texts = emptyList<List<String>>()
        withScene({ Column { NativeAccountSyncActivity(state) } }) {
            texts = mergedNodes().map { it.texts() }.filter { it.isNotEmpty() }
        }
        return texts
    }
}
