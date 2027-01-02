package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.loginRow
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryCursor
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryEvent
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryItem
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistorySource
import com.artemchep.keyguard.provider.nativeaccount.save.NativeItemHistory
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAskKind
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

internal fun SyncDevice.historyItem(id: String): NativeHistoryItem = locked {
    val row = checkNotNull(cipher(id)).data_
    NativeHistoryItem(accountId, id, row.collectionIds.single(), row.reprompt == BitwardenCipher.RepromptType.Password)
}

/** Accepted events for a short, fully synchronized test history. */
internal suspend fun SyncDevice.historyEvents(id: String): List<NativeHistoryEvent> {
    val history = testNativeAccountSave(manager).history
    val item = historyItem(id)
    val current = assertIs<NativeHistorySource.Current>(history.observe(item).first())
    assertFalse(current.partial)
    val page = assertNotNull(history.page(item, current))
    assertNull(page.next)
    return page.events
}

class NativeItemHistoryTest {
    @Test
    fun equalReceiptTimesAcrossBothKeysPageOncePerEntryInBlobOrder() = runBlocking {
        val a = firstDevice()
        val note = noteRow("Travel")
        val id = note.cipherId
        val expected = a.saved(NativeChange.NewItem(note)).entries.toMutableList()
        a.saved(NativeChange.NewItem(noteRow("Another item", notes = "Unrelated")))
        val save = testNativeAccountSave(a.manager)
        repeat(66) { i ->
            val change = if (i % 2 == 0) {
                NativeChange.Parts(id, listOf(NativePartChange.Set("/notes", text("Update $i"))))
            } else {
                NativeChange.View(id, listOf(NativePartChange.Set("/favorite", (i % 4 == 1).toString())))
            }
            val answer = save(a.accountId, NativeSave(listOf(change))).bind()
            expected += assertIs<NativeSaveAnswer.Saved>(answer).entries
        }
        a.driver.execute(null, "UPDATE nativeEntry SET receivedAt = 123", 0)
        val item = a.historyItem(id)
        val current = save.history.current(item)
        assertEquals(2, current.keys.size)
        assertNull(current.collection)
        val events = mutableListOf<NativeHistoryEvent>()
        var cursor: NativeHistoryCursor? = null
        do {
            val page = assertNotNull(save.history.page(item, current, cursor))
            assertEquals(minOf(30, expected.size - events.size), page.events.size)
            events += page.events
            cursor = page.next
            if (cursor != null) assertEquals(events.last().cursor, cursor)
        } while (cursor != null)
        assertEquals(expected.sortedDescending(), events.map { it.cursor.id })
        assertTrue(events.all { it.cursor.receivedAt == 123L })
        assertEquals(33, events.count { it.personal && "/favorite" in it.fields.changed })
        assertEquals(33, events.count { !it.personal && it.fields.changed == setOf("/notes") })
    }

    @Test
    fun lateAndDeletedEditsRemainAttributedWhenValuesAreMissingOrErased() = runBlocking {
        val driver = CountingDriver(openDriver())
        val a = firstDevice("A", driver)
        val id = loginRow("Travel", password = "Never surface this").also { a.saved(NativeChange.NewItem(it)) }.cipherId
        val b = pairDevice(a, "B", label = "Tablet")
        settle(listOf(a, b))
        b.now = TEST_NOW - 2.days
        val update = b.saved(NativeChange.Parts(id, listOf(NativePartChange.Set("/login/password", text("New")))))
        settle(listOf(a, b))
        val deletion = a.saved(NativeChange.Parts(id, listOf(NativePartChange.Delete("/login/password"))))
        val item = a.historyItem(id)
        val history = testNativeAccountSave(a.manager).history
        val current = history.current(item)
        val original = history.events(item, current)
        val remote = original.single { it.cursor.id in update.entries }
        val first = original.last { !it.personal }
        assertEquals(b.device, remote.device)
        assertEquals(a.store().person, remote.author)
        assertTrue(assertNotNull(remote.editedAt) < assertNotNull(first.editedAt))
        assertTrue(remote.cursor.receivedAt > first.cursor.receivedAt)
        assertEquals(setOf("/login/password"), remote.fields.changed)
        val removed = original.first()
        assertTrue(removed.cursor.id in deletion.entries)
        assertEquals(setOf("/login/password"), removed.fields.removed)
        assertTrue(removed.fields.changed.isEmpty())
        val payloads = a.database.nativePayloadQueries
        payloads.deleteByEntryId(a.accountId, remote.cursor.id.toByteArray())
        payloads.eraseKeepingBytes(1L, a.accountId, first.cursor.id.toByteArray())
        driver.payloadOpens = 0
        driver.inlinePayloads = 0
        driver.headers = 0
        driver.sealedHeaderReads = 0
        driver.pointHeaders = 0
        driver.itemLookups = 0
        driver.fullRebuildReads = 0
        driver.metadataLookups = 0
        val held = history.current(item)
        assertFalse(held.partial)
        val after = history.events(item, held)
        assertEquals(original.map { it.cursor }, after.map { it.cursor })
        assertEquals(0, driver.payloadOpens)
        assertEquals(0, driver.inlinePayloads)
        assertEquals(after.size, driver.headers)
        assertEquals(0, driver.sealedHeaderReads)
        assertEquals(0, driver.pointHeaders)
        assertEquals(0, driver.itemLookups)
        assertEquals(0, driver.fullRebuildReads)
        assertEquals(0, driver.metadataLookups)
        assertFalse("Travel" in held.toString())
        assertFalse("Never surface" in after.toString())
    }

    @Test
    fun onlyReadableCountingHeadersArePresentedAndOnlyMissingHeadersMakeHistoryPartial() = runBlocking {
        val a = firstDevice()
        val note = noteRow("Travel")
        val id = note.cipherId
        val kept = a.saved(NativeChange.NewItem(note)).entries
        val rejected = listOf("Void", "PendingCut", "CannotTell", null, "Counts")
        rejected.forEachIndexed { i, _ ->
            a.saved(NativeChange.Parts(id, listOf(NativePartChange.Set("/notes", text("Edit $i")))))
        }
        val item = a.historyItem(id)
        val history = testNativeAccountSave(a.manager).history
        val source = history.current(item)
        val all = history.events(item, source)
        val excluded = all.filterNot { it.cursor.id in kept }
        assertEquals(rejected.size, excluded.size)
        excluded.zip(rejected).forEach { (event, verdict) ->
            val readable = if (verdict == "Counts") 0L else 1L
            a.database.nativeEntryQueries.updateFacts(readable, 1, verdict, a.accountId, event.cursor.id.toByteArray())
        }
        assertEquals(kept.toSet(), history.events(item, source).map { it.cursor.id }.toSet())

        val asks = a.database.nativeAskQueries
        val missing = rejected.size.toByte()
        for (key in source.keys) {
            val collection = checkNotNull(key.collection).toByteArray()
            val target = key.item.toByteArray()
            asks.insert(a.accountId, collection, target, NativeAskKind.PAYLOAD, byteArrayOf(missing))
            assertFalse(history.current(item).partial)
            asks.insert(a.accountId, collection, target, NativeAskKind.HEADER, byteArrayOf(missing))
            assertTrue(history.current(item).partial)
            assertNull(history.page(item, source))
            asks.deleteByItem(a.accountId, collection, target)
            assertFalse(history.current(item).partial)
        }
    }

    @Test
    fun anUnrelatedEditDoesNotInvalidateTheCurrentHistoryOrItsCursor() = runBlocking {
        withTimeout(30.seconds) {
            val device = firstDevice()
            val selected = noteRow("Home")
            val other = noteRow("Work")
            device.saved(NativeChange.NewItem(selected), NativeChange.NewItem(other))
            val item = device.historyItem(selected.cipherId)
            val history = testNativeAccountSave(device.manager).history
            val updates = history.observe(item).produceIn(this)
            val initial = assertIs<NativeHistorySource.Current>(updates.receive())
            val change = NativePartChange.Set("/name", text("Updated"))
            device.saved(NativeChange.Parts(other.cipherId, listOf(change)))
            assertEquals(initial, history.current(item))
            assertNotNull(history.page(item, initial))
            device.saved(NativeChange.Parts(selected.cipherId, listOf(change)))
            assertEquals("Updated", assertIs<NativeHistorySource.Current>(updates.receive()).title)
            updates.cancel()
        }
    }

    @Test
    fun staleReadersCannotCrossAnItemEditAReverificationOrAnAccountBoundary() = runBlocking<Unit> {
        val a = firstDevice()
        val note = noteRow("Trip")
        val id = note.cipherId
        a.saved(NativeChange.NewItem(note))
        val item = a.historyItem(id)
        val history = testNativeAccountSave(a.manager).history
        val source = history.current(item)
        val first = history.events(item, source)
        val change = NativePartChange.Set("/name", text("Trip 2"))
        a.saved(NativeChange.Parts(id, listOf(change)))
        assertNull(history.page(item, source, first.last().cursor))
        val updated = history.current(item)
        assertEquals("Trip 2", updated.title)
        for (invalid in listOf(item.copy(accountId = "missing"), item.copy(collectionId = "different"))) {
            assertIs<NativeHistorySource.Restricted>(history.observe(invalid).first())
            assertFailsWith<NativeItemChangedException> { history.page(invalid, updated) }
        }
        val protect = NativePartChange.Set("/reprompt", text("Password"), whole = true)
        a.saved(NativeChange.Parts(id, listOf(protect)))
        assertIs<NativeHistorySource.Restricted>(history.observe(item).first())
        assertFailsWith<NativeItemChangedException> { history.page(item, updated) }
        assertEquals("Trip 2", history.current(a.historyItem(id)).title)
    }

    @Test
    fun purgeAndDeviceRemovalCloseAllHistoryReads() = runBlocking<Unit> {
        for (stop in listOf(false, true)) {
            val a = firstDevice()
            val note = noteRow("Trip")
            a.saved(NativeChange.NewItem(note))
            val item = a.historyItem(note.cipherId)
            val history = testNativeAccountSave(a.manager).history
            val source = history.current(item)
            if (stop) {
                pairDevice(a, "B")
                a.removeDevice(a.device)
            } else {
                checkNotNull(a.testAccount).purge(listOf(checkNotNull(ItemIds.item(note.cipherId))))
            }
            assertIs<NativeHistorySource.Restricted>(history.observe(item).first())
            assertFailsWith<NativeItemChangedException> { history.page(item, source) }
        }
    }

    private suspend fun NativeItemHistory.current(item: NativeHistoryItem) =
        assertIs<NativeHistorySource.Current>(observe(item).first())

    private suspend fun NativeItemHistory.events(
        item: NativeHistoryItem,
        source: NativeHistorySource.Current,
    ) = assertNotNull(page(item, source)).events
}
