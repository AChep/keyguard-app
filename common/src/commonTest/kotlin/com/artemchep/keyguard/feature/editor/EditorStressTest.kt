package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.home.vault.add.VaultScalars
import com.artemchep.keyguard.feature.home.vault.add.openVaultList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EditorStressTest {
    @Test
    fun typingDuringRefreshesSavesOneConsistentSnapshot() = editorWorkload {
        val item = editorItem(25)
        val fixture = openVaultList(item, editorScreen())
        val edits = 200
        val refreshEvery = 10
        repeat(edits) { i ->
            fixture.form.title.onChange("Draft $i")
            if (i % refreshEvery == 0) fixture.refresh(item.copy(notes = "Peer $i"))
            runCurrent()
            assertTrue(fixture.status.dirty && fixture.status.canSave)
            assertNull(fixture.status.review)
        }
        // Press Save twice before the most recent keystroke reaches the UI.
        fixture.form.title.onChange("Final title")
        val saved = mutableListOf<Triple<String, String, VaultVersion?>>()
        var completions = 0
        repeat(2) {
            fixture.editor.submit(
                lease = { {} },
                write = { input, version ->
                    saved += Triple(input.title, input.notes, version)
                    listOf(item.id)
                },
                onSaved = { completions++ },
            )
        }
        runCurrent()
        assertEquals(1, completions)
        val lastPeer = "Peer ${edits - refreshEvery}"
        assertEquals(Triple("Final title", lastPeer, fixture.updates.value.version), saved.single())
        closeEditor(fixture.scope)
    }

    @Test
    fun largeNoteSurvivesBurstsOfBackgroundUpdates() = editorWorkload {
        val item = editorItem(0)
        val fixture = openVaultList(item, editorScreen())
        val notes = fixture.scope.textFieldHandle(VaultScalars.notes.id)
        val prefix = "x".repeat(256 * 1024)
        repeat(50) { edit ->
            notes.onChange("$prefix-$edit")
            repeat(20) { fixture.refresh(item.copy(name = "Peer $edit-$it")) }
            runCurrent()
            val input = fixture.form.capture()
            assertEquals("Peer $edit-19", input.title)
            assertEquals("$prefix-$edit", input.notes)
            assertTrue(fixture.status.canSave)
        }
        closeEditor(fixture.scope)
    }

    @Test
    fun repeatedEditsAndMovesAgreeWithReferenceList() = editorWorkload {
        val random = Random(812)
        val item = editorItem(5)
        val fixture = openVaultList(item, editorScreen())
        val expected = item.fields.map { it.elementId.value to it.value }.toMutableList()
        val keys = fixture.keys
        repeat(150) { step ->
            val index = random.nextInt(expected.size)
            val value = "edit $step"
            val operation = random.nextInt(4)
            when {
                operation == 0 -> {
                    fixture.actions.add("field.text", null)
                    runCurrent()
                    assertNotNull(fixture.text(expected.size).onChange)(value)
                    expected.add("" to value)
                }

                operation == 1 -> {
                    val to = random.nextInt(expected.size)
                    expected.add(to, expected.removeAt(index))
                    keys.value = keys.value.toMutableList().apply { add(to, removeAt(index)) }
                }

                operation == 2 && expected.size > 1 -> {
                    val retired = assertNotNull(fixture.text(index).onChange)
                    expected.removeAt(index)
                    keys.value = keys.value.toMutableList().apply { removeAt(index) }
                    runCurrent()
                    retired("retired")
                }

                else -> {
                    assertNotNull(fixture.text(index).onChange)(value)
                    expected[index] = expected[index].first to value
                }
            }
            runCurrent()
            assertEquals(expected, fixture.fields.map { it.elementId.value to it.value }, "Step $step")
        }
        closeEditor(fixture.scope)
    }

    @Test
    fun retiredPagesAndEditorsReleaseJobsAndSubscriptions() = editorWorkload {
        val item = editorItem(5)
        repeat(3) {
            val fixture = openVaultList(item, editorScreen())
            assertEquals(1, fixture.updates.subscriptionCount.value)
            val original = fixture.page
            fixture.refresh(item.copy(fields = item.fields.reversed()))
            runCurrent()
            assertSame(original, fixture.page)
            fixture.refresh(item.copy(fields = item.fields.drop(1)))
            runCurrent()
            assertFalse(original.screenScope.isActive)
            assertTrue(fixture.page.screenScope.isActive)
            closeEditor(fixture.scope)
            assertEquals(0, fixture.updates.subscriptionCount.value)
            assertFalse(fixture.page.screenScope.isActive)
        }
    }

    @Test
    fun registeringAndRemovingFieldsKeepsExistingSubscriptions() = editorWorkload {
        val screen = editorScreen()
        val page = DraftFieldScope(screen, screen.screenScope, emptySet(), "")
        val first = page.mutablePersistedFlow("first") { "" }
        val counts = mutableListOf<Int>()
        backgroundScope.launch { first.subscriptionCount.collect { counts.add(it) } }
        screen.screenScope.launch { page.changes.collect() }
        runCurrent()
        repeat(100) {
            val field = page.mutablePersistedFlow("row.$it") { "" }
            runCurrent()
            assertEquals(1, field.subscriptionCount.value)
            page.clearPersistedFlow("row.$it")
            runCurrent()
            assertEquals(0, field.subscriptionCount.value)
        }
        assertEquals(listOf(1), counts.dropWhile { it == 0 })
        page.replacePage("next.", DraftEdits())
        runCurrent()
        assertEquals(0, first.subscriptionCount.value)
        closeEditor(screen)
    }
}
