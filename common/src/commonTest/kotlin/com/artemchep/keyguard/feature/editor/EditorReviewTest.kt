package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.SendVersion
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOptionalStringNullable
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.add.SendFields
import com.artemchep.keyguard.feature.send.add.SendForm
import com.artemchep.keyguard.feature.send.add.SendOwnershipData
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

@OptIn(ExperimentalCoroutinesApi::class)
class EditorReviewTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    private val original = createSend()
    private val row = BitwardenSend(
        accountId = original.accountId, sendId = original.id, accessId = original.accessId,
        revisionDate = original.revisionDate, service = BitwardenService(), name = original.name,
        notes = null, accessCount = 0, password = null,
    )
    private val writable = MutableStateFlow(true)
    private var revision = 0L
    private val updates = MutableStateFlow<EditSource<DSend, SendVersion>?>(source(original))

    private fun source(send: DSend) = EditSource(send, SendVersion(row, revision++))

    private suspend fun TestScope.open(
        scope: CoroutineScope = backgroundScope,
        screen: AddStateTestScope = AddStateTestScope(scope),
    ) = run {
        val form = SendForm(
            screen,
            SendAddRoute.Args(original.type, initialValue = original),
            MutableStateFlow(SendOwnershipData(original.accountId)),
        )
        val editor = form.editor(
            object : GetSends {
                override fun invoke() = flowOf(listOf(original))
                override fun observeForEdit(
                    accountId: String,
                    id: String,
                ) = updates
            },
            writable,
        )
        runCurrent()
        form to editor
    }

    @Test
    fun reviewIsTentativeAndOnlyChangedAlternativesNeedReselection() = runTest {
        val (form, editor) = open()
        form.title.onChange("mine")
        form.note.onChange("note")
        updates.value = source(original.copy(name = "saved", notes = "remote"))
        runCurrent()
        val draft = form.capture()
        val initial = assertNotNull(editor.state.value.review)
        assertNull(initial.dialog)
        initial.open()
        val first = editor.reviewDialog()
        assertEquals(listOf("title", "options.note"), first.items.map { it.id })
        assertEquals("mine", first.items.first().mine)
        assertEquals("saved", first.items.first().saved)
        assertNull(first.apply)
        first.choose("title", ConflictChoice.UseLatest)
        editor.reviewDialog().cancel()
        assertNull(editor.state.value.review?.dialog)
        assertEquals(draft, form.capture())
        assertNotNull(editor.state.value.review).open()
        val dialog = editor.reviewDialog()
        assertTrue(dialog.items.all { it.selected == null })
        first.choose("title", ConflictChoice.KeepMine)
        assertNull(editor.reviewDialog().items.first().selected)
        dialog.choose("title", ConflictChoice.UseLatest)
        dialog.choose("options.note", ConflictChoice.KeepMine)
        val obsolete = assertNotNull(editor.reviewDialog().apply)
        updates.value = source(original.copy(name = "newest", notes = "remote"))
        runCurrent()
        obsolete()
        val updated = editor.reviewDialog()
        assertEquals(dialog.id, updated.id)
        assertTrue(updated.items.first().changed)
        assertNull(updated.items.first().selected)
        assertEquals(ConflictChoice.KeepMine, updated.items.last().selected)
        assertNull(updated.apply)
        updated.choose("title", ConflictChoice.UseLatest)
        assertNotNull(editor.reviewDialog().apply)()
        assertEquals(draft.copy(title = "newest"), form.capture())
        assertTrue(editor.state.value.canSave)
        assertNull(editor.state.value.review)
    }

    @Test
    fun staleApplyCannotReplaceLiveTypingAndSubmitRevalidatesAfterApply() = runTest {
        val (form, editor) = open()
        form.title.onChange("mine")
        updates.value = source(original.copy(name = "saved"))
        runCurrent()
        fun submit() = editor.submit(
            lease = { error("No lease before review and validation") },
            write = { _, _ -> error("No write") },
            onSaved = {},
        )
        submit()
        editor.reviewDialog().choose("title", ConflictChoice.UseLatest)
        val apply = assertNotNull(editor.reviewDialog().apply)
        form.title.onChange("")
        apply()
        assertEquals("", form.capture().title)
        assertNull(editor.reviewDialog().apply)
        editor.reviewDialog().choose("title", ConflictChoice.KeepMine)
        assertNotNull(editor.reviewDialog().apply)()
        assertFalse(editor.state.value.canSave)
        assertTrue(editor.state.value.validation.hasErrors)
        submit()
        assertNotNull(editor.state.value.validationDialog)
    }

    @Test
    fun unreadableSendBlocksSavingAndCopyingUntilAValidRead() = runTest {
        val (form, editor) = open()
        form.title.onChange("draft")
        val codes = listOf(BitwardenService.Error.CODE_DECODING_FAILED, BitwardenService.Error.CODE_CONTENT_MISSING)
        for (code in codes) {
            val error = BitwardenService.Error(code, revisionDate = row.revisionDate)
            val broken = row.copy(service = row.service.copy(error = error))
            val version = SendVersion(broken, revision++)
            updates.value = EditSource(original.copy(service = broken.service), version)
            runCurrent()
            assertTrue(editor.state.value.unavailable)
            assertFalse(editor.state.value.canSubmit)
            assertFailsWith<StaleEditException> { version.verify(broken, version.counter, row.accountId) }
            updates.value = source(original)
            runCurrent()
            assertTrue(editor.state.value.canSave)
            assertEquals("draft", form.capture().title)
            val deleted = broken.service.copy(deleted = true)
            val tombstone = SendVersion(broken.copy(service = deleted), revision++)
            updates.value = EditSource(original.copy(service = deleted), tombstone)
            runCurrent()
            assertNull(editor.state.value.deleted)
            updates.value = source(original)
            runCurrent()
        }
    }

    @Test
    fun presetDateConflictMarksTheDurationSelector() = runTest {
        val (form, editor) = open()
        form.deletion.duration.value = 2.days
        updates.value = source(original.copy(deletedDate = original.revisionDate + 3.days))
        runCurrent()
        val review = assertNotNull(editor.state.value.review)
        assertEquals(setOf(SendFields.deletion.id), review.fieldIds)
        assertTrue(SendFields.deletionId in review.rowIds)
    }

    @Test
    fun onlyCredentialChangesRequireReviewForADirtyPassword() = runTest {
        val (form, editor) = open()
        form.access.value = DSend.AuthType.Password.name
        form.password.onChange("mine")
        updates.value = source(original)
        runCurrent()
        assertNull(editor.state.value.review)

        // Local saves can materialize an empty change set which disappears on sync.
        val renamed = original.copy(name = "renamed")
        val unchanged = row.copy(name = renamed.name, changes = BitwardenSend.Changes())
        updates.value = EditSource(renamed, SendVersion(unchanged, revision++))
        runCurrent()
        assertEquals(renamed.name, form.capture().title)
        assertNull(editor.state.value.review)
        updates.value = source(original)
        runCurrent()
        assertNull(editor.state.value.review)
        val removal = row.copy(changes = BitwardenSend.Changes(BitwardenOptionalStringNullable.Some(null)))
        assertFalse(SendVersion(removal, 1L).sameCredential(SendVersion(unchanged, 2L)))

        // Both writes leave the public Send projection unchanged.
        val changed = row.copy(password = "remote")
        updates.value = EditSource(original, SendVersion(changed, revision++))
        runCurrent()
        assertEquals(setOf("options.access"), assertNotNull(editor.state.value.review).fieldIds)
        assertNotNull(editor.state.value.review).open()
        editor.reviewDialog().choose("options.access", ConflictChoice.KeepMine)
        assertNotNull(editor.reviewDialog().apply)()
        assertNull(editor.state.value.review)

        val pending = changed.copy(changes = BitwardenSend.Changes(BitwardenOptionalStringNullable.Some("pending")))
        updates.value = EditSource(original, SendVersion(pending, revision++))
        runCurrent()
        assertEquals(setOf("options.access"), assertNotNull(editor.state.value.review).fieldIds)
        assertEquals("mine", form.capture().access.password)
    }

    @Test
    fun sensitiveValuesStayPrivateAndLockRetiresTheReview() = runTest {
        val job = Job(backgroundScope.coroutineContext[Job])
        val (form, editor) = open(CoroutineScope(backgroundScope.coroutineContext + job))
        form.text.onChange("private draft")
        form.access.value = DSend.AuthType.Password.name
        form.password.onChange("private password")
        updates.value = source(original.copy(text = DSend.Text("private saved", true), authType = DSend.AuthType.Email))
        runCurrent()
        assertNotNull(editor.state.value.review).open()
        val dialog = editor.reviewDialog()
        assertEquals(setOf("text.text", "options.access"), dialog.items.map { it.id }.toSet())
        for (item in dialog.items) {
            assertNull(item.mine)
            assertNull(item.saved)
            dialog.choose(item.id, ConflictChoice.UseLatest)
        }
        val apply = assertNotNull(editor.reviewDialog().apply)
        job.cancel()
        runCurrent()
        apply()
        assertNull(editor.state.value.review)
        assertEquals("private draft", form.capture().text)
    }

    @Test
    fun freshVersionPreservesChoicesButRejectsStaleApplyAndRevokedAccess() = runTest {
        val (form, editor) = open()
        form.title.onChange("mine")
        val saved = original.copy(name = "saved")
        updates.value = source(saved)
        runCurrent()
        assertNotNull(editor.state.value.review).open()
        editor.reviewDialog().choose("title", ConflictChoice.UseLatest)
        val previous = assertNotNull(editor.reviewDialog().apply)
        updates.value = source(saved.copy(accessCount = 3))
        runCurrent()
        previous()
        assertEquals("mine", form.capture().title)
        val dialog = editor.reviewDialog()
        assertEquals(ConflictChoice.UseLatest, dialog.items.single().selected)
        assertFalse(dialog.items.single().changed)
        val apply = assertNotNull(dialog.apply)
        writable.value = false
        runCurrent()
        apply()
        assertNull(editor.state.value.review)
        assertTrue(editor.state.value.unavailable)
        assertFalse(editor.state.value.canSave)
        assertEquals("mine", form.capture().title)
        assertNull(editor.state.value.deleted)
        writable.value = true
        runCurrent()
        assertNotNull(editor.state.value.review).open()
        assertNull(editor.reviewDialog().apply)
    }

    @Test
    fun convergingBeforeRenderDoesNotPromptOnExit() = runTest {
        val (form, editor) = open()
        form.title.onChange("mine")
        updates.value = source(original.copy(name = "saved"))
        runCurrent()
        assertNotNull(editor.state.value.review)
        form.title.onChange("saved")
        var exited = false
        editor.state.value.requestExit { exited = true }
        assertTrue(exited)
        assertTrue(editor.state.value.canSave)
        assertNull(editor.state.value.review)
        assertFalse(editor.state.value.dirty)
    }

    @Test
    fun staleWriteRechecksWithoutRetryingAndDistinguishesConvergence() = runTest {
        val screen = AddStateTestScope(backgroundScope)
        val (form, editor) = open(screen = screen)
        form.title.onChange("mine")
        var attempts = 0
        fun submit(next: DSend) = editor.submit(
            lease = { {} },
            write = { _, _ ->
                attempts++
                updates.value = source(next)
                throw StaleEditException()
            },
            onSaved = { error("A rejected write must not close the editor") },
        )
        submit(original.copy(notes = "updated"))
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(EditorState.SaveFeedback.SaveAgain, editor.state.value.saveFeedback)
        assertEquals("updated", form.capture().note)
        assertTrue(editor.state.value.canSave)
        submit(original.copy(name = "mine", notes = "updated"))
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(listOf("editor_save_interrupted", "editor_already_current"), screen.messages.map { it.title })
        assertEquals(EditorState.SaveFeedback.AlreadyCurrent, editor.state.value.saveFeedback)
        assertFalse(editor.state.value.dirty)
        form.title.onChange("another change")
        runCurrent()
        assertNull(editor.state.value.saveFeedback)
    }
}
