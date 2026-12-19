package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.editor.DraftEdits
import com.artemchep.keyguard.feature.editor.acceptSaved
import com.artemchep.keyguard.feature.editor.reviewDialog
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorChange.Kind
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultListEditingTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    private fun field(
        id: String,
        value: String = "same",
    ) = DSecret.Field(
        name = "name",
        value = value,
        type = DSecret.Field.Type.Text,
        elementId = ElementId(id),
    )

    private suspend fun TestScope.open(
        vararg rows: DSecret.Field,
        scope: AddStateTestScope = AddStateTestScope(backgroundScope),
    ) = openVaultList(createSecret("id").copy(fields = rows.toList()), scope)

    @Test
    fun identicalRowsSwapAndASecondUpdateKeepsTheDraftById() = runTest {
        val f = open(field("A"), field("B"))
        val oldPage = f.page
        val originalKey = f.items.first().id
        val control = f.text(0)
        f.sync(field("B"), field("A"))
        runCurrent()
        assertSame(oldPage, f.page)
        assertSame(control, f.text(1))
        assertEquals(listOf("B", "A"), f.fields.map { it.elementId.value })
        assertFalse(f.status.dirty)
        val old = assertNotNull(f.text(1).onChange)
        old("mine")
        f.sync(field("C"), field("A"), field("B", "remote"))
        runCurrent()
        assertNotSame(oldPage, f.page)
        old("late")
        runCurrent()
        assertNull(f.status.review)
        assertTrue(f.status.canSave)
        assertEquals(listOf("C", "A", "B"), f.fields.map { it.elementId.value })
        assertEquals(listOf("same", "mine", "remote"), f.fields.map { it.value })
        assertEquals(
            listOf(EditorChange("field", rowKey = originalKey, member = "text", elementId = "A")),
            f.status.changes,
        )
        f.sync(field("C"), field("A", "mine"), field("B", "remote"))
        runCurrent()
        assertFalse(f.status.dirty)
        assertTrue(f.status.canSave)
    }

    @Test
    fun repeatedRemoteMovesKeepTheEditedControlAndAdvanceTheBaseline() = runTest {
        val a = field("A", "one")
        val b = field("B", "two")
        val c = field("C", "three")
        val f = open(a, b, c)
        val page = f.page
        val edit = assertNotNull(f.text(1).onChange)
        edit("mine")
        f.sync(c, b, a)
        runCurrent()
        f.sync(b, a, c)
        runCurrent()
        assertSame(page, f.page)
        assertEquals(listOf("mine", "one", "three"), f.fields.map { it.value })
        assertEquals("B", f.status.changes.single().elementId)
        assertEquals(listOf(b, a, c), f.form.pages.value.args.initialValue?.fields)
        assertEquals(setOf("${f.items.first().id}.text"), page.checkpoint(page.edits()).keys)
        assertTrue(f.status.canSave)
        edit("two")
        runCurrent()
        assertFalse(f.status.dirty)
        val accepted = f.keys.value
        f.keys.value = accepted.reversed()
        runCurrent()
        assertEquals(listOf(EditorChange("field", Kind.Reordered)), f.status.changes)
        f.keys.value = accepted
        runCurrent()
        assertFalse(f.status.dirty)
    }

    @Test
    fun aMixedUpdateRebuildsAndTwoDifferentMovesStillRequireReview() = runTest {
        val a = field("A")
        val b = field("B")
        val c = field("C")
        val f = open(a, b, c)
        val page = f.page
        f.sync(b, a, c.copy(value = "updated"))
        runCurrent()
        assertNotSame(page, f.page)
        assertEquals("updated", f.fields.last().value)
        f.keys.value = f.keys.value.reversed()
        f.sync(a, b, c.copy(value = "updated"))
        runCurrent()
        assertFalse(f.status.canSave)
        assertEquals(listOf(EditorChange("field", Kind.Reordered)), f.status.review?.incoming)
        assertEquals(listOf("C", "A", "B"), f.fields.map { it.elementId.value })
        f.editor.acceptSaved()
        runCurrent()
        assertEquals(listOf("A", "B", "C"), f.fields.map { it.elementId.value })
        assertFalse(f.status.dirty)
    }

    @Test
    fun conflictingEditsAndDeletionRequireReviewAndRejectStaleActions() = runTest {
        val f = open(field("A"), field("B"))
        assertNotNull(f.text(1).onChange)("mine")
        f.sync(field("A"), field("B", "theirs"))
        runCurrent()
        val review = assertNotNull(f.status.review)
        assertFalse(f.status.canSave)
        assertTrue(f.items[1].id in review.rowIds)
        assertFalse(f.items[0].id in review.rowIds)
        assertEquals(listOf(EditorChange("field", member = "text", elementId = "B")), review.incoming)
        f.sync(field("A"))
        runCurrent()
        review.open()
        val deletion = assertNotNull(f.status.review)
        assertEquals(listOf(EditorChange("field", Kind.Removed, elementId = "B")), deletion.incoming)
        deletion.open()
        val dialog = f.editor.reviewDialog()
        assertFalse(dialog.items.single().canKeep)
        dialog.choose("details", ConflictChoice.KeepMine)
        assertNull(f.editor.reviewDialog().apply)
        assertEquals("mine", f.fields.last().value)
        dialog.choose("details", ConflictChoice.UseLatest)
        assertNotNull(f.editor.reviewDialog().apply)()
        runCurrent()
        assertEquals("A", f.fields.single().elementId.value)
        assertFalse(f.status.dirty)
        assertTrue(f.status.canSave)
    }

    @Test
    fun acceptingRemoteTextAdvancesPastLocalProgrammaticWrites() = runTest {
        val f = open(field("A", "old"))
        val id = f.items.first().id
        assertNotNull(f.text(0).onSetText)("mine")
        runCurrent()
        val local = f.text(0)
        f.sync(field("A", "theirs"))
        runCurrent()
        f.editor.acceptSaved()
        runCurrent()
        assertEquals(id, f.items.first().id)
        assertTrue(f.text(0).textRevision > local.textRevision)
        assertNotNull(local.onChange)("late")
        assertEquals("theirs", f.fields.single().value)
        assertFalse(f.status.dirty)
    }

    @Test
    fun usingLatestForOneConflictPreservesTheOtherEditedRow() = runTest {
        val f = open(field("A"), field("B"))
        assertNotNull(f.text(0).onChange)("keep")
        assertNotNull(f.text(1).onChange)("replace")
        f.sync(field("B", "theirs"), field("A"))
        runCurrent()
        f.editor.acceptSaved()
        runCurrent()
        assertEquals(listOf("theirs", "keep"), f.fields.map { it.value })
        assertEquals("A", f.status.changes.single().elementId)
        assertTrue(f.status.canSave)
    }

    @Test
    fun localDeletionAcceptsChangesToASurvivorButConflictsWithAnEditOfTheRemovedRow() = runTest {
        val f = open(field("A"), field("B"))
        f.keys.value = f.keys.value.drop(1)
        f.sync(field("A"), field("B", "updated"))
        runCurrent()
        assertTrue(f.status.canSave)
        assertEquals("updated", f.fields.single().value)
        assertEquals(Kind.Removed, f.status.changes.single().kind)
        assertEquals("A", f.status.changes.single().elementId)
        f.sync(field("A", "updated"), field("B", "updated"))
        runCurrent()
        assertFalse(f.status.canSave)
        assertEquals("A", f.status.review?.incoming?.single()?.elementId)
    }

    @Test
    fun localReorderAndAdditionSurviveContentChangesButTwoOrdersConflict() = runTest {
        val f = open(field("A"), field("B"), field("C"))
        f.keys.value = f.keys.value.reversed()
        f.actions.add("field.text", null)
        runCurrent()
        assertNotNull(f.text(3).onChange)("new")
        f.sync(field("A", "synced"), field("B"), field("C"))
        runCurrent()
        assertNull(f.status.review)
        assertEquals(listOf("C", "B", "A", ""), f.fields.map { it.elementId.value })
        assertEquals(listOf("same", "same", "synced", "new"), f.fields.map { it.value })
        assertEquals(listOf(Kind.Added, Kind.Reordered), f.status.changes.map { it.kind })
        f.sync(field("B"), field("A", "synced"), field("C"))
        runCurrent()
        assertFalse(f.status.canSave)
        assertEquals(listOf(EditorChange("field", Kind.Reordered)), f.status.review?.incoming)
    }

    @Test
    fun restoredRowsFollowTheirOriginalIds() = runTest {
        val f = open(field("A"), field("B"))
        assertNotNull(f.text(1).onChange)("restored")
        f.keys.value = f.keys.value.reversed()
        runCurrent()
        val restored = open(field("A"), field("B"), scope = f.scope)
        assertEquals(listOf("B", "A"), restored.fields.map { it.elementId.value })
        assertEquals("restored", restored.fields.first().value)
        assertEquals("B", restored.status.changes.last().elementId)
    }

    @Test
    fun unrelatedSectionsKeepLocalEditsAcrossARefreshAndAConflict() {
        val original = createSecret("id").copy(fields = listOf(field("id")))
        val before = original.editorInput(original)
        val tags = mapOf("tag.items" to listOf("mine"))
        val draft = before.copy(details = before.details.copy(edits = DraftEdits(tags)))
        val remote = original.copy(uris = listOf(DSecret.Uri(uri = "https://example.org"))).editorInput(original)
        val merged = assertNotNull(reconcileVaultLists(before, draft, remote))
        assertEquals(DraftEdits(tags), merged.details.edits)
        assertEquals(remote.details.stored?.uris, merged.details.stored?.uris)
        val conflict = original.copy(tags = listOf("theirs")).editorInput(original)
        assertNull(reconcileVaultLists(before, draft, conflict))
        val edits = tags + ("ssh_bookmark.keys" to emptyList<String>())
        val mixed = draft.copy(details = draft.details.copy(edits = DraftEdits(edits)))
        assertEquals(setOf("ssh_bookmark.keys"), takeLatestDetails(mixed, conflict).details.edits.keys)
    }

    @Test
    fun duplicateAndMissingIdsNeverAuthorizeAMerge() = runTest {
        for (id in listOf("", "duplicate")) {
            val f = open(field(id), field(id))
            assertNotNull(f.text(1).onChange)("mine")
            f.sync(field(id, "theirs"), field(id))
            runCurrent()
            assertFalse(f.status.canSave)
            assertEquals(listOf(EditorChange("field")), f.status.review?.incoming)
            assertNull(f.status.changes.single().elementId)
            assertEquals("mine", f.fields.last().value)
        }
    }
}
