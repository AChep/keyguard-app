package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.loginRow
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHandBack
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewPayload
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Devices of one person that sync a private account by sessions only, each on a real database,
 * joined by streams in memory: items made, edited, trashed and deleted
 * for good on different devices, sessions run in different orders, cut in the middle and run
 * again, every device's process state thrown away between rounds. After every arrival each
 * device is compared with a rebuild of what it holds.
 */
class NativeSyncTest {
    @Test
    fun `two devices end with the same statements, entries, payloads and rows`() {
        val a = firstDevice("A")
        val kept = noteRow("Kept", notes = "One")
        val edited = loginRow("Edited")
        a.saved(NativeChange.NewItem(kept), NativeChange.NewItem(edited))
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        assertSynced(a, b)
        assertEquals("Kept", assertNotNull(b.cipher(kept.cipherId)).data_.name)

        // Edited on B, trashed on A, a new item on each, and one deleted for good on B.
        b.saved(NativeChange.Parts(edited.cipherId, listOf(NativePartChange.Set("/name", text("Edited on B")))))
        a.saved(NativeChange.Parts(kept.cipherId, listOf(NativePartChange.Set("/deletedDate", text(TRASHED)))))
        val gone = noteRow("Gone")
        a.saved(NativeChange.NewItem(gone))
        val onB = noteRow("Made on B")
        b.saved(NativeChange.NewItem(onB))
        settle(listOf(a, b))
        assertSynced(a, b)
        assertIs<NativeHostAnswer.Signed>(b.purge(listOf(b.read(gone.cipherId))))
        settle(listOf(b, a))
        assertSynced(a, b)

        listOf(a, b).forEach { device ->
            assertEquals("Edited on B", assertNotNull(device.cipher(edited.cipherId)).data_.name, "$device")
            assertNotNull(assertNotNull(device.cipher(kept.cipherId)).data_.deletedDate, "$device")
            assertNull(device.cipher(gone.cipherId), "$device")
            assertEquals("Made on B", assertNotNull(device.cipher(onB.cipherId)).data_.name, "$device")
            assertEquals(0L, device.inboxCount(), "$device")
        }
    }

    @Test
    fun `three devices in different orders, with sessions cut in the middle, end the same`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val c = pairDevice(b, "C")
        val random = Random(7)
        val items = List(3) { noteRow("Item $it", notes = "Text") }
        items.forEach { a.saved(NativeChange.NewItem(it)) }
        assertTrue(settle(listOf(a, b, c), order = { it.shuffled(random) }, budget = 7) > 0, "No session was cut.")
        assertSynced(a, b, c)

        // Each device changes something while apart, then they meet in another order.
        b.saved(NativeChange.Parts(items[0].cipherId, listOf(NativePartChange.Set("/name", text("From B")))))
        c.saved(NativeChange.Parts(items[1].cipherId, listOf(NativePartChange.Set("/notes", text("From C")))))
        a.saved(NativeChange.Parts(items[2].cipherId, listOf(NativePartChange.Set("/deletedDate", text(TRASHED)))))
        c.saved(NativeChange.NewItem(noteRow("Made on C")))
        assertTrue(settle(listOf(c, a, b), order = { it.shuffled(random) }, budget = 5) > 0, "No session was cut.")
        assertSynced(a, b, c)
        assertTrue(listOf(a, b, c).all { it.arrivals.get() > 0 })
        listOf(a, b, c).forEach { device ->
            assertEquals("From B", assertNotNull(device.cipher(items[0].cipherId)).data_.name, "$device")
            assertEquals("From C", assertNotNull(device.cipher(items[1].cipherId)).data_.notes, "$device")
            assertNotNull(assertNotNull(device.cipher(items[2].cipherId)).data_.deletedDate, "$device")
        }
    }

    @Test
    fun unreadableAlternativeCannotBeAcknowledgedEvenWhenKeepingTheWinner() {
        val a = firstDevice("A")
        val item = noteRow("Item", notes = "Original")
        a.saved(NativeChange.NewItem(item))
        val b = pairDevice(a, "B")
        settle(listOf(a, b))
        a.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("A")))))
        b.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("B")))))
        settle(listOf(a, b))
        val review = testNativeAccountSave(a.manager).review
        fun field() = runBlocking { review.conflicts(a.accountId, item.cipherId).single() }
        val first = field()
        val winner = assertNotNull(first.winner)
        val other = first.alternatives.single { it.entry != winner }
        a.locked {
            a.driver.execute(
                null,
                "UPDATE nativePayload SET state = 'unreadable' WHERE accountId = ? AND entryId = ?",
                2,
            ) {
                bindString(0, a.accountId)
                bindBytes(1, other.entry.toByteArray())
            }
        }
        val incomplete = field()
        assertTrue(!incomplete.complete)
        val unreadable = incomplete.alternatives.single { it.entry == other.entry }
        assertNull(unreadable.json)
        assertEquals(NativeReviewPayload.Unavailable, unreadable.payload)
        assertTrue(!incomplete.missing)
        runBlocking {
            assertFailsWith<NativeItemChangedException> { review.resolve(a.accountId, first, winner) }
            assertFailsWith<NativeItemChangedException> { review.resolve(a.accountId, incomplete, winner) }
        }
        assertEquals(incomplete, field())
        a.database.nativePayloadQueries.deleteByEntryId(a.accountId, other.entry.toByteArray())
        val absent = field()
        assertTrue(absent.missing)
        assertTrue(!absent.complete)
        assertEquals(NativeReviewPayload.Missing, absent.alternatives.single { it.entry == other.entry }.payload)
        runBlocking {
            assertFailsWith<NativeItemChangedException> { review.resolve(a.accountId, absent, winner) }
        }
    }

    @Test
    fun anotherEditDuringReviewRequiresAnotherChoiceAndDeletionSurvivesRestart() {
        val a = firstDevice("A")
        val item = noteRow("Item", notes = "Before")
        a.saved(NativeChange.NewItem(item))
        val b = pairDevice(a, "B")
        val c = pairDevice(a, "C")
        val devices = listOf(a, b, c)
        settle(devices)
        a.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Delete("/notes"))))
        b.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("B")))))
        c.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("C")))))
        settle(listOf(a, b))
        val review = testNativeAccountSave(a.manager).review
        val first = runBlocking { review.conflicts(a.accountId, item.cipherId).single() }
        val deletion = first.alternatives.single { it.deleted }
        assertTrue(deletion.available)
        settle(devices)
        runBlocking {
            assertFailsWith<NativeItemChangedException> { review.resolve(a.accountId, first, deletion.entry) }
            val current = review.conflicts(a.accountId, item.cipherId).single()
            assertEquals(3, current.alternatives.size)
            review.resolve(a.accountId, current, deletion.entry)
        }
        settle(devices)
        devices.forEach { device ->
            device.restart()
            assertNull(assertNotNull(device.cipher(item.cipherId)).data_.notes)
            val after = testNativeAccountSave(device.manager).review
            assertTrue(runBlocking { after.conflicts(device.accountId, item.cipherId).isEmpty() })
        }
        assertSynced(a, b, c)
    }

    @Test
    fun `two devices that change one part while apart end with the same winner and the same value also there`() {
        val a = firstDevice("A")
        val item = noteRow("Item", notes = "Before")
        a.saved(NativeChange.NewItem(item))
        val b = pairDevice(a, "B")
        settle(listOf(a, b))

        a.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("From A")))))
        b.saved(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("From B")))))
        settle(listOf(a, b))
        assertSynced(a, b)

        val fieldOn = { device: SyncDevice ->
            device.locked {
                val store = device.store()
                val header = checkNotNull(store.header(firstEntryOf(device, item.cipherId))).header
                val key = store.statements().itemOf(header)
                com.artemchep.keyguard.feature.nativeaccount.pass.answerItem(store, key)
                    .fields.getValue(com.artemchep.keyguard.feature.nativeaccount.model.FieldPath("/notes")).field
            }
        }
        val onA = fieldOn(a)
        val onB = fieldOn(b)
        assertEquals(onA.winner, onB.winner)
        assertEquals(onA.alsoThere, onB.alsoThere)
        assertEquals(1, onA.alsoThere.size)
        val shown = assertNotNull(a.cipher(item.cipherId)).data_.notes
        assertEquals(shown, assertNotNull(b.cipher(item.cipherId)).data_.notes)
        assertTrue(shown == "From A" || shown == "From B")

        // Ordinary edits never acknowledge an unseen alternative.
        listOf(a, b).forEach { device ->
            val change = NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("After"))))
            val answer = device.save(change)
            val handedBack = assertIs<NativeSaveAnswer.HandedBack>(answer, "$device")
            assertIs<NativeHandBack.AlsoThere>(handedBack.reasons.single(), "$device")
        }
        val review = testNativeAccountSave(a.manager).review
        val field = runBlocking { review.conflicts(a.accountId, item.cipherId).single() }
        assertEquals("/notes", field.path)
        assertEquals(setOf(text("From A"), text("From B")), field.alternatives.map { it.json }.toSet())
        val chosen = field.alternatives.single { it.entry != field.winner }
        runBlocking {
            val partial = field.copy(alternatives = listOf(chosen))
            assertFailsWith<NativeItemChangedException> { review.resolve(a.accountId, partial, chosen.entry) }
            review.resolve(a.accountId, field, chosen.entry)
            assertFailsWith<NativeItemChangedException> { review.resolve(a.accountId, field, chosen.entry) }
            assertTrue(review.conflicts(a.accountId, item.cipherId).isEmpty())
        }
        settle(listOf(a, b))
        assertSynced(a, b)
        assertEquals(chosen.json, text(checkNotNull(b.cipher(item.cipherId)?.data_?.notes)))
        assertIs<NativeSaveAnswer.Saved>(
            b.save(NativeChange.Parts(item.cipherId, listOf(NativePartChange.Set("/notes", text("Later"))))),
        )
    }

    @Test
    fun `the person's own, a favourite and a folder, made on one device shows on the other`() {
        val a = firstDevice("A")
        val item = noteRow("Item")
        a.saved(NativeChange.NewItem(item))
        val b = pairDevice(a, "B")
        val folderId = newCipherId()
        a.saved(NativeChange.NewFolder(folder(folderId, "Work")))
        a.saved(
            NativeChange.View(
                item.cipherId,
                listOf(NativePartChange.Set("/favorite", "true"), NativePartChange.Set("/folderId", text(folderId))),
            ),
        )
        settle(listOf(a, b))
        assertSynced(a, b)
        val row = assertNotNull(b.cipher(item.cipherId)).data_
        assertTrue(row.favorite)
        assertEquals(folderId, row.folderId)
        assertEquals("Work", b.database.folderQueries.getByFolderId(folderId).executeAsOne().data_.name)
    }

    private fun folder(
        folderId: String,
        name: String,
    ) = BitwardenFolder(
        accountId = "",
        folderId = folderId,
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(),
        name = name,
    )

    /** The id of an entry of the item [cipherId], as the device holds it. */
    private fun firstEntryOf(
        device: SyncDevice,
        cipherId: String,
    ): com.artemchep.keyguard.feature.nativeaccount.model.Id {
        val item = com.artemchep.keyguard.feature.nativeaccount.body.ItemIds.item(cipherId)!!
        val row = device.database.nativeEntryQueries.getByAccountId(device.accountId).executeAsList()
            .first { it.item?.contentEquals(item.toByteArray()) == true }
        return com.artemchep.keyguard.feature.nativeaccount.model.Id.of(row.entryId)
    }

    private companion object {
        const val TRASHED = "2026-11-18T00:00:00Z"
    }
}
