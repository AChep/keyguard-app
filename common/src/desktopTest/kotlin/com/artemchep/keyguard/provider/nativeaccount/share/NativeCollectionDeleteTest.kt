package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.provider.nativeaccount.fullRow
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeleteMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeletePreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

/**
 * A collection deleted for good: the preview says what goes and who keeps a
 * copy, the command deletes only what the preview showed, the host's devices keep nothing, and
 * those of a guest who read it keep a read-only copy.
 */
class NativeCollectionDeleteTest {
    @Test
    fun `the preview counts the items, those in the trash apart, and names who keeps a copy`() {
        val cast = castWithItems()
        val preview = cast.h1.deletePreview(cast.family)
        assertEquals("Family", preview.name)
        assertEquals(2, preview.items)
        assertEquals(1, preview.trashed)
        assertEquals(listOf(cast.ann, cast.ben).sorted(), preview.mayKeep)
        val empty = cast.h1.deletePreview(cast.h1.hostCreate("Empty"))
        assertEquals(0, empty.items + empty.trashed)
        assertEquals(emptyList(), empty.mayKeep)
    }

    @Test
    fun `the host's devices keep nothing of it, and a guest's keep one read-only copy`() {
        val cast = castWithItems()
        val work = noteRow("Work")
        cast.h1.saved(NativeChange.NewItem(work, cast.work.toString()))
        settleRecorded(cast.devices)
        assertTrue(cast.h1.files().isNotEmpty())
        val rows = cast.a1.readRows(cast.family)
        assertEquals(3, rows.size)
        val mark = cast.h1.deletePreview(cast.family).mark
        val before = cast.h1.locked { cast.h1.store().statements().statements.keys }
        val answer = cast.h1.delete(cast.family, mark)
        val signed = assertIs<NativeHostAnswer.Signed>(answer).statements.single()
        assertEquals(cast.family, assertIs<CollectionDelete>(cast.h1.state().counting[signed]).collection)
        assertEquals(before + signed, cast.h1.locked { cast.h1.store().statements().statements.keys })
        settleRecorded(cast.devices)

        listOf(cast.h1, cast.h2).forEach { host ->
            assertNull(host.collectionRow(cast.family.toString()), "$host")
            assertEquals(emptyMap(), host.readRows(cast.family), "$host")
            assertEquals(0, host.copyCount(), "$host")
            assertNotNull(host.cipher(work.cipherId), "$host")
            val late = host.save(NativeChange.NewItem(noteRow("Late"), cast.family.toString()))
            assertIs<NativeSaveAnswer.Refused>(late, "$host")
        }
        listOf(cast.a1, cast.a2, cast.b1).forEach { guest ->
            assertEquals(emptyMap(), guest.readRows(cast.family), "$guest")
            assertEquals(1, guest.copyCount(), "$guest")
            val keptNames = guest.keptRows(cast.family).values.map { it.name }.toSet()
            assertEquals(rows.values.map { it.name }.toSet(), keptNames, "$guest")
            val kept = assertNotNull(guest.collectionRow(checkNotNull(guest.keptCollectionId(cast.family))), "$guest")
            assertTrue(kept.readOnly, "$guest")
        }
        assertEquals(0, cast.c1.copyCount(), "Cy never read it.")
        assertEquals(
            NativeCollectionDeletePreviewAnswer.Refused(StatementRefusal.NoSuchCollection),
            cast.h1.deletePreviewAnswer(cast.family),
        )
    }

    @Test
    fun `an item, a reader or a name that changed since the preview deletes nothing`() {
        val cast = castWithItems()
        val added = noteRow("Added")
        val changes = listOf<Pair<String, () -> Unit>>(
            "an item of a guest's" to {
                cast.a1.saved(NativeChange.NewItem(added, cast.family.toString()))
                handOver(cast.a1, cast.h1)
            },
            "a field" to {
                cast.h1.saved(NativeChange.Parts(added.cipherId, listOf(NativePartChange.Set("/notes", text("New")))))
            },
            "an item deleted for good" to { cast.h1.purge(listOf(cast.h1.read(added.cipherId))) },
            "a reader" to { cast.h1.hostGrant(cast.family, cast.cy, GrantLevel.View) },
            "a reader gone" to {
                cast.h1.hostRemove(RemovalTarget.Revoke(cast.h1.grantOf(cast.family, cast.cy)))
            },
            "a name" to { cast.h1.saved(NativeChange.CollectionName(cast.family.toString(), "Relatives")) },
        )
        changes.forEach { (what, change) ->
            val mark = cast.h1.deletePreview(cast.family).mark
            change()
            val statements = cast.h1.locked { cast.h1.store().statements().statements.keys }
            assertEquals(NativeHostAnswer.PlanChanged, cast.h1.delete(cast.family, mark), what)
            assertEquals(statements, cast.h1.locked { cast.h1.store().statements().statements.keys }, what)
            assertNotNull(cast.h1.collectionRow(cast.family.toString()), what)
        }
        // What is written elsewhere, and the mark of another collection.
        val mark = cast.h1.deletePreview(cast.family).mark
        cast.h1.saved(NativeChange.NewItem(noteRow("Elsewhere"), cast.work.toString()))
        cast.h1.hostRemove(RemovalTarget.PersonRemove(cast.cy))
        assertEquals(mark, cast.h1.deletePreview(cast.family).mark)
        assertEquals(NativeHostAnswer.PlanChanged, cast.h1.delete(cast.work, mark))
        // Deleted on the host's other device meanwhile.
        settleRecorded(listOf(cast.h1, cast.h2))
        cast.h2.hostDelete(cast.family)
        handOver(cast.h2, cast.h1)
        assertEquals(NativeHostAnswer.PlanChanged, cast.h1.delete(cast.family, mark))
    }

    @Test
    fun `only the host's device deletes a collection, and only one that exists`() {
        val cast = castWithItems()
        val refused = { reason: StatementRefusal -> NativeCollectionDeletePreviewAnswer.Refused(reason) }
        assertEquals(refused(StatementRefusal.NotHost), cast.a1.deletePreviewAnswer(cast.family))
        assertEquals(refused(StatementRefusal.NoSuchCollection), cast.h1.deletePreviewAnswer(cast.ann))
    }

    @Test
    fun `the files of a deleted collection go from the host's device once its payloads are erased`() {
        val cast = castWithItems()
        val file = cast.h1.files().single()
        cast.h1.hostDelete(cast.family)
        // The payloads of a deleted collection stay for 30 days, and the files they list with them.
        runBlocking { cast.h1.blobs.sweep(cast.h1.accountId) }
        assertEquals(listOf(file), cast.h1.files())
        cast.h1.clockPass(cast.h1.now + 31.days)
        cast.h1.clockPass(cast.h1.now + 32.days)
        runBlocking { cast.h1.blobs.sweep(cast.h1.accountId) }
        assertEquals(emptyList(), cast.h1.files())
    }

    // ------------------------------------------------------------------------ support

    /**
     * The cast, settled, with three items in Family: one with a file, one with every kind of
     * member, and one in the trash.
     */
    private fun castWithItems(): Cast = cast().also { cast ->
        cast.h1.addItemWithFiles("Doc", cast.family, "a.bin" to Random(3).nextBytes(FILE_BYTES))
        cast.h1.saved(NativeChange.NewItem(fullRow(ItemIds(cast.h1.primitives), CLOCK), cast.family.toString()))
        val trashed = noteRow("Trashed").copy(deletedDate = cast.h1.now)
        cast.h1.saved(NativeChange.NewItem(trashed, cast.family.toString()))
        settleRecorded(cast.devices)
    }

    private fun SyncDevice.delete(
        collection: Id,
        mark: NativeCollectionDeleteMark,
    ): NativeHostAnswer = command { db, seed, now, after ->
        deleteCollection(db, accountId, collection, mark, seed, now, after)
    }

    /** The names of the blob files [this] device keeps. */
    private fun SyncDevice.files(): List<String> = Files.walk(blobRoot).use { paths ->
        paths.filter { Files.isRegularFile(it) }.map { it.fileName.toString() }.sorted().toList()
    }

    private companion object {
        const val FILE_BYTES = 3_000
        const val CLOCK = 1_794_960_000_000uL
    }
}
