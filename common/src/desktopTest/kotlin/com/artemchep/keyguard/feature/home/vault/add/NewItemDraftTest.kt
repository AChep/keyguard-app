package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.EditorController
import com.artemchep.keyguard.feature.editor.PreparedOwnership
import com.artemchep.keyguard.feature.editor.RowDescriptor
import com.artemchep.keyguard.feature.editor.closeEditor
import com.artemchep.keyguard.feature.editor.editorScreen
import com.artemchep.keyguard.feature.editor.editorWorkload
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NewItemDraftTest {
    private val login = AddRoute.Args(type = DSecret.Type.Login)
    private val owner = VaultOwnershipData("account", FolderInfo.None, null, emptySet())
    private val ciphers = object : GetCiphers {
        override fun invoke() = flowOf(emptyList<DSecret>())
    }

    private class Screen(
        val scope: AddStateTestScope,
        val form: VaultForm,
        val editor: EditorController<VaultInput, VaultVersion>,
        val fields: DraftFieldScope,
        val destination: MutableStateFlow<VaultOwnershipData>,
    )

    private suspend fun TestScope.open(
        store: EditorDraftStore,
        args: AddRoute.Args = login,
        accountId: String = "account",
        scope: AddStateTestScope = editorScreen(),
    ): Screen {
        val ownership = PreparedOwnership(
            owner.copy(accountId = accountId),
            flowOf(emptyList()),
            MutableStateFlow(accountId),
        )
        val draft = assertNotNull(scope.openVaultDraft(args, store, accountId))
        val form = VaultForm(scope, args, draft, ownership)
        val editor = form.editor(ciphers)
        val fields = form.fields(scope)
        val destination = ownership.bind(fields).stateSink
        return Screen(scope, form, editor, fields, destination)
    }

    private suspend fun TestScope.leaveDraft(
        store: EditorDraftStore,
        title: String,
        accountId: String = "account",
        args: AddRoute.Args = login,
    ) {
        val screen = open(store, args, accountId)
        screen.form.loaded(screen.fields)
        screen.form.title.onChange(title)
        runCurrent()
        assertNull(screen.editor.state.value.restoredDraft)
        closeEditor(screen.scope)
    }

    @Test
    fun opensDirectlyWithTheSharedNoticeAndDiscardClearsOnlyThisAccountAndType() = editorWorkload {
        AddCipherFixture().use { fixture ->
            fixture.database.insertUploadTestAccount("other")
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
            val card = AddRoute.Args(type = DSecret.Type.Card)
            leaveDraft(store, "my login")
            leaveDraft(store, "other login", "other")
            leaveDraft(store, "my card", args = card)

            val resumed = open(store)
            resumed.form.loaded(resumed.fields)
            runCurrent()
            val state = resumed.editor.state
            assertEquals("my login", resumed.form.capture().title)
            assertTrue(resumed.scope.messages.isEmpty())
            assertTrue(resumed.scope.intents.isEmpty())
            assertTrue(state.value.dirty && state.value.canSave)
            assertNull(state.value.review)
            assertNull(state.value.answerExit)
            val notice = assertNotNull(state.value.restoredDraft)
            assertFalse(notice.reselectFiles)
            resumed.form.title.onChange("additional edits")
            runCurrent()
            assertEquals(notice.updatedAt, state.value.restoredDraft?.updatedAt)
            assertNotNull(notice.discard)()
            assertTrue(state.value.confirmingReset)
            assertNotNull(state.value.answerExit)(false)
            assertEquals("additional edits", resumed.form.capture().title)
            assertNotNull(state.value.restoredDraft?.discard)()
            assertNotNull(state.value.answerExit)(true)
            runCurrent()
            assertEquals("", resumed.form.capture().title)
            assertFalse(state.value.dirty)
            assertNull(state.value.restoredDraft)
            closeEditor(resumed.scope)

            val blank = open(store)
            assertEquals("", blank.form.capture().title)
            assertNull(blank.editor.state.value.restoredDraft)
            closeEditor(blank.scope)
            val other = open(store, accountId = "other")
            assertEquals("other login", other.form.capture().title)
            closeEditor(other.scope)
            val otherType = open(store, card)
            assertEquals("my card", otherType.form.capture().title)
            closeEditor(otherType.scope)
        }
    }

    @Test
    fun unlockingKeepsLiveEditsAndTheOriginalRestoreNotice() = editorWorkload {
        AddCipherFixture().use { fixture ->
            val manager = UploadTestVaultDatabaseManager(fixture.database)
            leaveDraft(EditorDraftStore(manager), "draft")
            val restored = open(EditorDraftStore(manager))
            restored.form.loaded(restored.fields)
            runCurrent()
            val notice = assertNotNull(restored.editor.state.value.restoredDraft)
            restored.form.title.onChange("live edits")
            runCurrent()

            val unlocked = open(EditorDraftStore(manager), scope = restored.scope)
            unlocked.form.loaded(unlocked.fields)
            runCurrent()
            assertEquals("live edits", unlocked.form.capture().title)
            assertEquals(notice.updatedAt, unlocked.editor.state.value.restoredDraft?.updatedAt)
            assertTrue(unlocked.scope.messages.isEmpty())
            closeEditor(unlocked.scope)
        }
    }

    @Test
    fun manuallyRevertingTheDraftDismissesTheNoticeAndClearsRecovery() = editorWorkload {
        AddCipherFixture().use { fixture ->
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
            leaveDraft(store, "draft")
            val resumed = open(store)
            resumed.form.loaded(resumed.fields)
            runCurrent()
            assertNotNull(resumed.editor.state.value.restoredDraft)
            resumed.form.title.onChange("")
            runCurrent()
            assertFalse(resumed.editor.state.value.dirty)
            assertNull(resumed.editor.state.value.restoredDraft)
            closeEditor(resumed.scope)
            val blank = open(store)
            assertEquals("", blank.form.capture().title)
            assertNull(blank.editor.state.value.restoredDraft)
            closeEditor(blank.scope)
        }
    }

    @Test
    fun discardResetsThePageAndFurtherEditsStillRecover() = editorWorkload {
        AddCipherFixture().use { fixture ->
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
            val first = open(store)
            first.destination.value = owner.copy(folder = FolderInfo.New("folder"))
            first.form.loaded(first.fields)
            runCurrent()
            closeEditor(first.scope)

            val resumed = open(store)
            resumed.form.loaded(resumed.fields)
            runCurrent()
            val state = resumed.editor.state
            assertEquals(FolderInfo.New("folder"), resumed.destination.value.folder)
            assertNotNull(state.value.restoredDraft?.discard)()
            assertNotNull(state.value.answerExit)(true)
            runCurrent()
            val fields = resumed.form.fields(resumed.scope)
            val destination = assertNotNull(resumed.form.ownership).bind(fields).stateSink
            resumed.form.loaded(fields)
            runCurrent()
            assertEquals(owner, destination.value)
            assertFalse(state.value.dirty)
            assertNull(state.value.restoredDraft)
            resumed.form.title.onChange("replacement")
            runCurrent()
            assertNull(state.value.restoredDraft)
            closeEditor(resumed.scope)
            val next = open(store)
            next.form.loaded(next.fields)
            runCurrent()
            assertEquals("replacement", next.form.capture().title)
            assertNotNull(next.editor.state.value.restoredDraft)
            closeEditor(next.scope)
        }
    }

    @Test
    fun prefilledFormsLeaveTheExistingDraftIntactAndExitCanStillDiscard() = editorWorkload {
        AddCipherFixture().use { fixture ->
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
            leaveDraft(store, "draft")
            val proposal = open(store, login.copy(password = "generated"))
            proposal.form.loaded(proposal.fields)
            runCurrent()
            assertEquals("generated", proposal.form.capture().password)
            assertEquals("", proposal.form.capture().title)
            assertNull(proposal.editor.state.value.restoredDraft)
            proposal.form.title.onChange("another title")
            runCurrent()
            assertEquals("editor_draft_occupied", proposal.scope.messages.single().title)
            closeEditor(proposal.scope)
            val resumed = open(store)
            resumed.form.loaded(resumed.fields)
            runCurrent()
            assertEquals("draft", resumed.form.capture().title)
            val state = resumed.editor.state
            var closed = false
            state.value.requestExit { closed = true }
            assertFalse(state.value.confirmingReset)
            assertNotNull(state.value.answerExit)(true)
            runCurrent()
            assertTrue(closed)
            closeEditor(resumed.scope)
            val blank = open(store)
            assertEquals("", blank.form.capture().title)
            closeEditor(blank.scope)
        }
    }

    private suspend fun Screen.uris(initial: List<DSecret.Uri>) = fields.vaultRows(
        section = VaultSectionRegistry.uris.rows,
        initial = initial,
        initialType = { "uri" },
        confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        factories = listOf(
            UriRowFactory(
                ConfirmationRouteFactoryDefault,
                object : GetAutofillDefaultMatchDetection {
                    override fun invoke() = flowOf(DSecret.Uri.MatchType.Domain)
                },
                object : CipherUnsecureUrlCheck {
                    override fun invoke(value: String) = false
                },
            ),
        ),
        afterList = {},
    )

    @Test
    fun newSessionRestoresOwnershipPrefillsAndHiddenRowsWithoutRestoringLocalFiles() = editorWorkload {
        AddCipherFixture().use { fixture ->
            fixture.database.insertUploadTestAccount("other")
            val manager = UploadTestVaultDatabaseManager(fixture.database)
            val args = login.copy(
                autofill = AddRoute.Args.Autofill(webDomain = "example.com", username = "alice", password = "secret"),
            )
            val first = open(EditorDraftStore(manager), args)
            val destination = owner.copy(accountId = "other", folder = FolderInfo.New("folder"))
            first.destination.value = destination
            val row = RowDescriptor("field.items.a", "field.text")
            val file = RowDescriptor("attachment.items.b", "attachment")
            first.fields.mutablePersistedFlow("field.keys") { emptyList<RowDescriptor>() }.value = listOf(row)
            first.fields.textFieldHandle("${row.key}.text", "hidden")
            first.fields.mutablePersistedFlow("${row.key}.conceal") { true }
            first.fields.mutablePersistedFlow("attachment.keys") { emptyList<RowDescriptor>() }.value = listOf(file)
            first.fields.mutablePersistedFlow("${file.key}.identity") { "file:///temporary" }
            first.uris(listOf(DSecret.Uri("https://example.com")))
            runCurrent()
            first.form.loaded(first.fields)
            runCurrent()
            val id = first.scope.mutablePersistedFlow<String?>("editor.draft.id") { null }.value
            val stored = fixture.database.editorDraftQueries.findNewItemById(assertNotNull(id), "Login").executeAsOne()
            assertEquals("other", stored.accountId)
            assertFalse("newAccountId" in assertNotNull(stored.payload))
            val next = EditorDraftStore(manager)
            val resumed = open(next, accountId = "other")
            val uris = resumed.uris(emptyList())
            resumed.form.loaded(resumed.fields)
            runCurrent()
            assertTrue(resumed.scope.messages.isEmpty())
            assertTrue(assertNotNull(resumed.editor.state.value.restoredDraft).reselectFiles)
            assertEquals(destination, resumed.destination.value)
            assertEquals("example.com", resumed.form.capture().title)
            assertEquals("alice", resumed.form.capture().username)
            assertEquals("secret", resumed.form.capture().password)
            assertEquals("https://example.com", assertNotNull(uris.capture()).single().uri)
            val fields = resumed.fields
            assertEquals(listOf(row), fields.mutablePersistedFlow("field.keys") { emptyList<RowDescriptor>() }.value)
            assertTrue(fields.mutablePersistedFlow("${row.key}.conceal") { false }.value)
            assertEquals("hidden", fields.textFieldHandle("${row.key}.text").sink.value.text)
            assertTrue(fields.mutablePersistedFlow("attachment.keys") { emptyList<RowDescriptor>() }.value.isEmpty())
            assertEquals("", fields.mutablePersistedFlow("${file.key}.identity") { "" }.value)
            closeEditor(first.scope)
            closeEditor(resumed.scope)
        }
    }

    private fun DraftFieldScope.gpgKey(initial: GeneratedGpgKey) = mutablePersistedFlow(
        "gpgKey.gpgKey",
        serialize = { json, key: GeneratedGpgKey -> json.encodeToString(key) },
        deserialize = { json, value: String -> json.decodeFromString<GeneratedGpgKey>(value) },
    ) { initial }

    @Test
    fun suppliedKeySurvivesWithoutAnyEditsToTheKeyControl() = editorWorkload {
        AddCipherFixture().use { fixture ->
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
            val key = GeneratedGpgKey("private", "public", "fingerprint", null, "user", "type")
            val args = AddRoute.Args(type = DSecret.Type.GpgKey)
            val first = open(store, args.copy(gpgKey = key, name = "prefill"))
            first.fields.gpgKey(key)
            first.form.loaded(first.fields)
            runCurrent()
            closeEditor(first.scope)
            val resumed = open(store, args)
            assertEquals("prefill", resumed.form.capture().title)
            assertEquals(key, resumed.fields.gpgKey(key.copy(privateKeyArmored = "")).value)
            closeEditor(resumed.scope)
        }
    }
}
