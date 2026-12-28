package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxDownload
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Each sync group keeps its own partial download, see [KeyguardObjectDownloads]. */
class KeyguardObjectDownloadsTest {
    private val bytes = byteArrayOf(1, 2, 3, 4)

    private fun RelayMailboxDownload.receivePart() {
        etag = "\"18f2a3b4c5-a\""
        append(bytes, bytes.size)
    }

    @Test
    fun `a partial download of a group survives a fetch in another group`() = runTest {
        val downloads = KeyguardObjectDownloads()
        downloads.visit("group-a", "key").withDownload("a", "item-a") { it.receivePart() }
        downloads.visit("group-b", "key").withDownload("b", "item-b") {
            assertEquals(0L, it.size)
            it.receivePart()
        }

        downloads.discardIf("group-b") { it == "b" }
        assertNull(downloads.heldItem("group-b"))
        downloads.visit("group-a", "key").withDownload("a", "item-a") {
            assertContentEquals(bytes, it.take())
        }
        assertNull(downloads.heldItem("group-a"))
    }

    @Test
    fun `cancellation cannot restore a download discarded during the fetch`() = runTest {
        val downloads = KeyguardObjectDownloads()
        val fetch = launch(start = CoroutineStart.UNDISPATCHED) {
            downloads.visit("group", "old").withDownload("a", "item-a") {
                it.receivePart()
                awaitCancellation()
            }
        }
        downloads.retainKey("group", "new")
        fetch.cancelAndJoin()
        assertNull(downloads.heldItem("group"))
    }

    @Test
    fun `a retiring visit cannot cache a fetch started after the group leaves`() = runTest {
        val downloads = KeyguardObjectDownloads()
        val retiring = downloads.visit("group", "key")
        downloads.discard("group")
        retiring.withDownload("a", "item-a") { it.receivePart() }
        assertNull(downloads.heldItem("group"))
    }

    @Test
    fun `a visit with an old key cannot displace a new download`() = runTest {
        val downloads = KeyguardObjectDownloads()
        val retiring = downloads.visit("group", "old")
        downloads.retainKey("group", "new")
        downloads.visit("group", "new").withDownload("a", "item-new") { it.receivePart() }
        retiring.withDownload("a", "item-old") { it.receivePart() }
        assertEquals("item-new", downloads.heldItem("group"))
    }

    @Test
    fun `a late fetch cannot overwrite a newer partial download`() = runTest {
        val downloads = KeyguardObjectDownloads()
        val visit = downloads.visit("group", "key")
        visit.withDownload("a", "item-a") { first ->
            first.receivePart()
            visit.withDownload("b", "item-b") { it.receivePart() }
        }
        assertEquals("item-b", downloads.heldItem("group"))
    }
}
