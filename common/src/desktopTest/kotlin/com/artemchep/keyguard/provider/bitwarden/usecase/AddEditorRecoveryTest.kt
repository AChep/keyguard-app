package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.SendVersion
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.RowDescriptor
import com.artemchep.keyguard.feature.editor.acceptSaved
import com.artemchep.keyguard.feature.editor.openEditorDraft
import com.artemchep.keyguard.feature.editor.reviewDialog
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.VaultForm
import com.artemchep.keyguard.feature.navigation.ExitGuard
import com.artemchep.keyguard.feature.navigation.ExitPrompt
import com.artemchep.keyguard.feature.navigation.requestExit
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.add.SendForm
import com.artemchep.keyguard.feature.send.add.SendOwnershipData
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.request
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AddEditorRecoveryTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    private suspend fun TestScope.observe(
        fixture: AddCipherFixture,
        form: VaultForm,
    ) = run {
        val row = fixture.rows().single()
        val current = row.data_.toDomain(UploadTestPasswordStrength)
        val source = EditSource(current, CipherVersion(row.accountId, row.cipherId, row.dataRevCounter))
        val editor = form.editor(object : GetCiphers {
            override fun invoke() = flowOf(listOf(current))
            override fun observeForEdit(
                accountId: String,
                id: String,
            ) = flowOf(source)
        })
        val fields = form.fields(backgroundScope)
        fields.textFieldHandle("tag.draft")
        current.fields.firstOrNull()?.let { field ->
            fields.textFieldHandle("field.initial.0.text", field.value.orEmpty())
            fields.mutablePersistedFlow("field.initial.0.conceal") { field.type == DSecret.Field.Type.Hidden }
        }
        form.loaded(fields)
        runCurrent()
        editor
    }

    @Test
    fun discardRestoresTheLatestVersionAndFutureEditsStillRecover() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val (first, screen) = openCipher(fixture)
            val original = observe(fixture, first)
            first.title.onChange("draft")
            runCurrent()
            assertNull(original.state.value.restoredDraft)
            val (warm, _) = openCipher(fixture, scope = screen)
            assertNull(observe(fixture, warm).state.value.restoredDraft)
            fixture.insert(fixture.rows().single().data_.copy(name = "synced"))
            val (form, fresh) = openCipher(fixture)
            val row = fixture.rows().single()
            val id = assertNotNull(fresh.mutablePersistedFlow<String?>("editor.draft.id") { null }.value)
            fun stored() = fixture.database.editorDraftQueries
                .findDraft(row.accountId, "note", row.cipherId, null, id, null)
                .executeAsOne()
            val checkpoint = stored()
            assertNotNull(checkpoint.payload)
            val editor = observe(fixture, form)
            val restored = assertNotNull(editor.state.value.restoredDraft)
            assertEquals(checkpoint.updatedAt, restored.updatedAt.toEpochMilliseconds())
            assertTrue(fresh.messages.isEmpty())
            assertNotNull(editor.state.value.review)
            form.title.onChange("additional edit")
            runCurrent()
            assertEquals(restored.updatedAt, editor.state.value.restoredDraft?.updatedAt)
            assertNotNull(restored.discard)()
            assertTrue(editor.state.value.confirmingReset)
            assertFalse(editor.state.value.canSubmit)
            val cancel = assertNotNull(editor.state.value.answerExit)
            cancel(false)
            assertEquals("additional edit", form.capture().title)
            assertNotNull(editor.state.value.restoredDraft?.discard)()
            cancel(true) // A stale response must not answer the new question.
            assertTrue(editor.state.value.confirmingReset)
            assertNotNull(editor.state.value.answerExit)(true)
            assertTrue(editor.state.value.discardingDraft)
            editor.state.value.requestExit { error("Exited during reset") }
            runCurrent()
            assertEquals("synced", form.capture().title)
            assertNull(editor.state.value.review)
            assertNull(editor.state.value.restoredDraft)
            assertFalse(editor.state.value.dirty)
            assertTrue(editor.state.value.canSave)
            assertNull(stored().payload)
            form.title.onChange("additional edit")
            runCurrent()
            assertNull(editor.state.value.restoredDraft)
            val (next, _) = openCipher(fixture)
            assertNotNull(observe(fixture, next).state.value.restoredDraft)
            assertEquals("additional edit", next.capture().title)
        }
    }

    @Test
    fun aLostLeaseCannotDiscardAnotherEditorsDraft() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val (first, _) = openCipher(fixture)
            observe(fixture, first)
            first.title.onChange("recovered")
            runCurrent()
            val (form, scope) = openCipher(fixture)
            val editor = observe(fixture, form)
            val (other, _) = openCipher(fixture)
            observe(fixture, other)
            other.title.onChange("another window")
            runCurrent()
            assertNotNull(editor.state.value.restoredDraft?.discard)()
            assertNotNull(editor.state.value.answerExit)(true)
            runCurrent()
            assertEquals("editor_draft_discard_error", scope.messages.single().title)
            assertEquals("recovered", form.capture().title)
            assertNotNull(editor.state.value.restoredDraft?.discard)
            val (next, _) = openCipher(fixture)
            observe(fixture, next)
            assertEquals("another window", next.capture().title)
        }
    }

    @Test
    fun freshEditorsRecoverOnlyChangedControlsAndRejectAnUnverifiedBaseline() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request().copy(note = "untouched"))
            val (form, scope) = openCipher(fixture)
            observe(fixture, form)
            scope.textFieldHandle("title").onChange("draft")
            runCurrent()
            val (verified, _) = openCipher(fixture)
            val verifiedState = observe(fixture, verified).state.value
            assertEquals("draft", verified.capture().title)
            assertTrue(verifiedState.dirty && verifiedState.canSave)
            assertNull(verifiedState.review)
            fixture.insert(fixture.rows().single().data_.copy(name = "newer", notes = "synced"))
            val (conflicted, _) = openCipher(fixture)
            val editor = observe(fixture, conflicted)
            assertEquals("draft", conflicted.capture().title)
            assertEquals("synced", conflicted.capture().notes)
            assertFalse(editor.state.value.canSave)
            assertNotNull(editor.state.value.review)
            val (again, _) = openCipher(fixture)
            val recovered = observe(fixture, again)
            assertFalse(recovered.state.value.canSave)
            recovered.acceptSaved()
            runCurrent()
            assertEquals("newer", again.capture().title)
            assertFalse(recovered.state.value.dirty)
            assertNull(recovered.state.value.restoredDraft)
            val (clean, _) = openCipher(fixture)
            assertFalse(observe(fixture, clean).state.value.dirty)
        }
    }

    @Test
    fun hiddenTextNeverBindsToTheVisibleRowThatTookItsPosition() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val hidden = BitwardenCipher.Field(type = BitwardenCipher.Field.Type.Hidden, value = "original")
            val visible = BitwardenCipher.Field(type = BitwardenCipher.Field.Type.Text, value = "visible")
            val cipher = fixture.rows().single().data_.copy(fields = listOf(hidden, visible))
            fixture.insert(cipher)
            val (form, scope) = openCipher(fixture)
            observe(fixture, form)
            scope.textFieldHandle("field.initial.0.text").onChange("hidden draft")
            runCurrent()
            fixture.insert(cipher.copy(fields = listOf(visible, hidden)))
            repeat(2) { attempt ->
                val (again, fresh) = openCipher(fixture)
                val editor = observe(fixture, again)
                assertEquals("visible", fresh.textFieldHandle("field.initial.0.text").sink.value.text)
                assertFalse(editor.state.value.canSave)
                val conflict = assertNotNull(editor.state.value.review)
                conflict.open()
                assertFalse(editor.reviewDialog().items.single().canKeep)
                if (attempt == 1) {
                    editor.acceptSaved()
                    runCurrent()
                    assertTrue(editor.state.value.canSave)
                }
            }
        }
    }

    @Test
    fun recoveredTitleDoesNotEraseANewAutofillProposal() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request().copy(type = DSecret.Type.Login, login = CreateRequest.Login(password = "old")))
            val (form, scope) = openCipher(fixture)
            observe(fixture, form)
            scope.textFieldHandle("title").onChange("draft")
            runCurrent()
            val (again, _) = openCipher(fixture, password = "proposed")
            val editor = observe(fixture, again)
            assertEquals("draft", again.capture().title)
            assertEquals("proposed", again.capture().password)
            assertTrue(editor.state.value.canSave)
            val page = again.fields(backgroundScope)
            val uris = page.mutablePersistedFlow("uri.keys") { emptyList<RowDescriptor>() }
            uris.value = listOf(RowDescriptor("uri.initial.0", "uri"))
            again.loaded(page)
            runCurrent()
            assertNotNull(editor.state.value.restoredDraft?.discard)()
            assertNotNull(editor.state.value.answerExit)(true)
            runCurrent()
            assertNull(again.pages.value.args.autofill)
            assertEquals("old", again.capture().password)
            again.loaded(again.fields(backgroundScope))
            runCurrent()
            assertFalse(editor.state.value.dirty)
        }
    }

    @Test
    fun aVetoFromAnotherEditorKeepsTheFirstDraftWritable() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val (form, scope) = openCipher(fixture)
            val editor = observe(fixture, form)
            val title = scope.textFieldHandle("title")
            title.onChange("first")
            runCurrent()
            val guards = listOf<ExitGuard>(assertNotNull(scope.exitGuard), { it(false) })
            val prompt = ExitPrompt()
            guards.requestExit(prompt) { error("veto ignored") }
            assertNull(editor.state.value.answerExit)
            assertNotNull(prompt.question)(true)
            runCurrent()
            guards.requestExit { error("veto ignored") }
            assertNotNull(editor.state.value.answerExit)(true)
            runCurrent()
            title.onChange("still editing")
            runCurrent()
            val (fresh, _) = openCipher(fixture)
            assertTrue(observe(fixture, fresh).state.value.dirty)
            assertEquals("still editing", fresh.capture().title)
        }
    }

    @Test
    fun confirmedDiscardDeletesTheRecoveredDraft() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val (form, scope) = openCipher(fixture)
            val editor = observe(fixture, form)
            scope.textFieldHandle("title").onChange("mine")
            runCurrent()
            var closed = false
            editor.state.value.requestExit { closed = true }
            assertNotNull(editor.state.value.answerExit)(true)
            runCurrent()
            assertTrue(closed)
            val (fresh, _) = openCipher(fixture)
            assertFalse(observe(fixture, fresh).state.value.dirty)
            assertEquals("Report", fresh.capture().title)
        }
    }

    @Test
    fun passwordOnlySendChangeRequiresReviewAndInvalidLimitIsRestored() = runTest {
        AddCipherFixture().use { fixture ->
            val db = fixture.database
            val target = DraftTarget("account", "Text", sendId = "s")
            val row = BitwardenSend(
                accountId = "account", sendId = "s", accessId = "i", revisionDate = Instant.fromEpochSeconds(1),
                service = BitwardenService(), name = "title", notes = null, accessCount = 0, password = "old",
            )
            val item = createSend(id = "s", accountId = "account")
                .copy(authType = DSend.AuthType.Password, hasPassword = true)
            suspend fun open() = run {
                val scope = newScreen()
                val saved = db.sendQueries.getBySendId("s").executeAsOne()
                val version = SendVersion(saved.data_, saved.dataRevCounter)
                val draft = scope.openEditorDraft(EditorDraftStore(UploadTestVaultDatabaseManager(db)), target)
                val form = SendForm(
                    scope,
                    SendAddRoute.Args(item.type, initialValue = item),
                    MutableStateFlow(SendOwnershipData("account")),
                    draft,
                )
                val editor = form.editor(object : GetSends {
                    override fun invoke() = flowOf(listOf(item))
                    override fun observeForEdit(
                        accountId: String,
                        id: String,
                    ) = flowOf(EditSource(item, version))
                })
                runCurrent()
                form to editor
            }
            db.sendQueries.insert(data = row, accountId = "account", sendId = "s")
            val (draft, _) = open()
            draft.password.onChange("new")
            draft.limit.onChange("invalid")
            runCurrent()
            db.sendQueries.insert(data = row.copy(password = "other"), accountId = "account", sendId = "s")
            val (again, editor) = open()
            assertEquals("invalid", again.capture().limit)
            assertEquals("new", again.capture().access.password)
            assertFalse(editor.state.value.canSave)
            assertEquals(2, assertNotNull(editor.state.value.review).fieldIds.size)
            assertNotNull(editor.state.value.restoredDraft)
            editor.acceptSaved()
            assertEquals("", again.capture().access.password)
            assertTrue(editor.state.value.canSave)
            again.limit.onChange("another invalid value")
            runCurrent()
            val (reopened, next) = open()
            assertNotNull(next.state.value.restoredDraft?.discard)()
            assertNotNull(next.state.value.answerExit)(true)
            runCurrent()
            assertNull(next.state.value.restoredDraft)
            assertFalse(next.state.value.dirty)
            assertEquals("", reopened.capture().access.password)
            assertTrue(next.state.value.canSave)
        }
    }
}

private fun TestScope.newScreen() = AddStateTestScope(backgroundScope)

private suspend fun TestScope.openCipher(
    fixture: AddCipherFixture,
    password: String? = null,
    scope: AddStateTestScope = newScreen(),
): Pair<VaultForm, AddStateTestScope> {
    val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
    val row = fixture.rows().single()
    val original = row.data_.toDomain(UploadTestPasswordStrength)
    val target = DraftTarget(original.accountId, "note", cipherId = original.id)
    val autofill = password?.let { AddRoute.Args.Autofill(password = it, webDomain = "example.com") }
    val args = AddRoute.Args(initialValue = original, autofill = autofill)
    val form = VaultForm(scope, args, scope.openEditorDraft(store, target))
    return form to scope
}
