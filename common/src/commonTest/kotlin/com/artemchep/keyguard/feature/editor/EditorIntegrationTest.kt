package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.SendVersion
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.VaultEditAccess
import com.artemchep.keyguard.feature.home.vault.add.VaultForm
import com.artemchep.keyguard.feature.home.vault.add.editorInput
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.add.SendForm
import com.artemchep.keyguard.feature.send.add.SendOwnershipData
import com.artemchep.keyguard.feature.send.add.sendInput
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class EditorIntegrationTest {
    @BeforeTest
    fun start() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun stop() {
        Dispatchers.resetMain()
    }

    @Test
    fun sendGuardsBeforeRenderAndSavesCanonicalInputOnce() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val args = SendAddRoute.Args(DSend.Type.Text, text = "Prefilled")
        val form = SendForm(scope, args, MutableStateFlow(SendOwnershipData("account")))
        val controller = form.editor(object : GetSends {
            override fun invoke() = flowOf(emptyList<DSend>())
        })
        assertFalse(controller.state.value.dirty)
        form.title.onChange("Draft")
        var exits = 0
        scope.exitGuard!!.invoke { if (it) exits++ }
        assertEquals(0, exits)
        assertNotNull(controller.state.value.answerExit)(false)
        form.title.setText("")
        scope.exitGuard!!.invoke { if (it) exits++ }
        assertEquals(1, exits)
        var saves = 0
        var releases = 0
        form.title.onChange("Name")
        form.text.onChange("New text")
        repeat(2) {
            controller.submit(
                lease = { { releases++ } },
                write = { input, version ->
                    assertNull(version)
                    assertEquals("New text", input.request(args.type, version).text.text)
                    saves++
                    listOf("id")
                },
                onSaved = { scope.exitGuard!!.invoke { if (it) exits++ } },
            )
        }
        runCurrent()
        assertEquals(1, saves)
        assertEquals(1, releases)
        assertEquals(2, exits)
    }

    @Test
    fun cancellationBeforeTheSaveStartsReleasesDroppedFiles() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val form = SendForm(scope, SendAddRoute.Args(DSend.Type.Text), MutableStateFlow(SendOwnershipData("account")))
        val controller = form.editor(object : GetSends {
            override fun invoke() = flowOf(emptyList<DSend>())
        })
        form.title.onChange("Name")
        form.text.onChange("Contents")
        var leases = 0
        var releases = 0
        controller.submit(
            lease = {
                leases++
                { releases++ }
            },
            write = { _, _ -> error("Cancelled before writing") },
            onSaved = { error("Unexpected save") },
        )
        assertEquals(1, leases)
        backgroundScope.cancel()
        runCurrent()
        assertEquals(1, releases)
    }

    @Test
    fun invalidSubmitChecksLiveInputsBeforeLeasingAndDismissesOnlyTheCurrentDialog() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val args = SendAddRoute.Args(DSend.Type.Text, name = "Valid")
        val form = SendForm(scope, args, MutableStateFlow(SendOwnershipData("a")))
        val controller = form.editor(object : GetSends {
            override fun invoke() = flowOf(emptyList<DSend>())
        })
        fun submit() = controller.submit(
            lease = { error("Invalid form must not lease files") },
            write = { _, _ -> error("Unexpected write") },
            onSaved = { error("Unexpected navigation") },
        )
        assertTrue(controller.state.value.canSave)
        form.title.onChange(" ")
        form.limit.onChange("not a number")
        form.access.value = DSend.AuthType.Email.name
        form.emails.onChange("one@example.com, invalid")
        form.expiration.duration.value = 30.days
        submit()
        val dialog = assertNotNull(controller.state.value.validationDialog)
        assertEquals(
            listOf("title", "options.max_access_count", "options.access.emails", "options.expiration_date_as_duration"),
            dialog.errors.map { it.fieldId },
        )
        assertFalse(controller.state.value.canSubmit)
        submit()
        assertEquals(dialog.id, controller.state.value.validationDialog?.id)
        dialog.dismiss()
        assertTrue(controller.state.value.canSubmit)
        assertFalse(controller.state.value.canSave)
        submit()
        dialog.dismiss()
        assertNotNull(controller.state.value.validationDialog)
        form.title.onChange("Title")
        form.limit.onChange("")
        form.emails.onChange("one@example.com, two@example.com")
        form.expiration.duration.value = 7.days
        runCurrent()
        assertNull(controller.state.value.validationDialog)
        assertTrue(controller.state.value.canSave)
        form.expiration.duration.value = Duration.INFINITE
        runCurrent()
        assertTrue(controller.state.value.canSave)
    }

    @Test
    fun preselectedFileNeedsConfirmationUntilCleared() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val args = SendAddRoute.Args(
            type = DSend.Type.File,
            selectedFile = FilePickerResult(uri = leParseUri("content://send/file"), name = "file", size = 42L),
        )
        val form = SendForm(scope, args, MutableStateFlow(SendOwnershipData("account")))
        val controller = form.editor(object : GetSends {
            override fun invoke() = flowOf(emptyList<DSend>())
        })
        assertTrue(controller.state.value.dirty)
        assertEquals(listOf("file.uri", "file.name", "file.size"), controller.state.value.changes.map { it.id })
        form.fileUri.value = null
        form.fileName.setText("")
        form.fileSize.value = null
        runCurrent()
        assertFalse(controller.state.value.dirty)
        assertFalse(controller.state.value.canSave)
    }

    @Test
    fun liveCipherRefreshAndDeleteUseTheSameHandlesAsTheScreen() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val original = createSecret("id", name = "Old")
        fun source(
            value: DSecret,
            revision: Long,
        ) = EditSource(value, CipherVersion(value.accountId, value.id, revision))
        val updates = MutableStateFlow<EditSource<DSecret, CipherVersion>?>(source(original, 1L))
        val form = VaultForm(scope, AddRoute.Args(initialValue = original))
        val editor = form.editor(object : GetCiphers {
            override fun invoke() = flowOf(listOf(original))
            override fun observeForEdit(
                accountId: String,
                id: String,
            ) = updates
        })
        val fields = form.fields(backgroundScope)
        form.loaded(fields)
        runCurrent()
        assertTrue(editor.state.value.canSave)
        val titleHandle = fields.textFieldHandle("title")
        val oldControl = titleHandle.editAt(titleHandle.sink.value.revision)
        fields.textFieldHandle("notes.note").onChange("My note")
        updates.value = source(original.copy(name = "Synced"), 2L)
        runCurrent()
        oldControl("Late event")
        assertEquals("Synced", titleHandle.sink.value.text)
        assertEquals("My note", form.capture().notes)
        assertEquals(listOf(EditorChange("notes.note")), editor.state.value.changes)
        assertTrue(editor.state.value.dirty)
        updates.value = source(original.copy(notes = "Their note"), 3L)
        runCurrent()
        assertFalse(editor.state.value.canSave)
        assertEquals(listOf(EditorChange("notes.note")), editor.state.value.review?.incoming)
        val previous = assertNotNull(editor.state.value.review)
        assertEquals(setOf("misc.note"), previous.rowIds)
        fields.textFieldHandle("notes.note").onChange("My updated note")
        previous.open()
        assertEquals("My updated note", form.capture().notes)
        val current = assertNotNull(editor.state.value.review)
        assertTrue(previous.token != current.token)
        editor.acceptSaved()
        assertEquals("Their note", form.capture().notes)
        assertFalse(editor.state.value.dirty)
        assertTrue(editor.state.value.changes.isEmpty())

        fields.textFieldHandle("totp").onChange("local key")
        val remote = original.copy(notes = "Their note", login = DSecret.Login(totpUnsupported = "remote key"))
        updates.value = source(remote, 4L)
        runCurrent()
        val keyReview = assertNotNull(editor.state.value.review)
        assertEquals(setOf("totp"), keyReview.fieldIds)
        assertEquals(setOf("login.totp"), keyReview.rowIds)
        editor.acceptSaved()
        assertEquals("remote key", form.capture().totp)
        updates.value = null
        runCurrent()
        assertFalse(editor.state.value.unavailable)
        assertNotNull(editor.state.value.deleted)
        assertFalse(editor.state.value.canSave)
    }

    @Test
    fun refreshRejectsAnOldPageAndCapturesCurrentControlsBeforeLaunchingTheWrite() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val original = createSecret("id")
        val version = CipherVersion(original.accountId, original.id, 1L)
        val updates = MutableStateFlow(EditSource(original, version))
        val form = VaultForm(scope, AddRoute.Args(initialValue = original))
        val editor = form.editor(object : GetCiphers {
            override fun invoke() = flowOf(listOf(original))
            override fun observeForEdit(
                accountId: String,
                id: String,
            ) = updates
        })
        val old = form.fields(backgroundScope)
        form.loaded(old)
        runCurrent()
        val latest = original.copy(tags = listOf("synced"))
        updates.value = EditSource(latest, version.copy(counter = 2))
        runCurrent()
        val current = form.fields(backgroundScope)
        form.loaded(current)
        runCurrent()
        var leases = 0
        val writes = mutableListOf<String>()
        fun save(page: DraftFieldScope) {
            editor.submit(
                lease = {
                    leases++
                    {}
                },
                capture = { if (form.isCurrent(page)) page.textFieldHandle("tag.draft").sink.value.text else null },
                write = { input, stored, tag ->
                    assertEquals(updates.value.version, stored)
                    assertEquals("new title", input.title)
                    writes += tag
                    listOf(original.id)
                },
                onSaved = { _, tag -> assertEquals("current", tag) },
            )
        }
        save(old)
        runCurrent()
        assertEquals("editor_not_ready", scope.messages.single().title)
        assertEquals(0, leases)
        assertTrue(editor.state.value.canSave)
        current.textFieldHandle("title").onChange("new title")
        val tag = current.textFieldHandle("tag.draft")
        tag.onChange("current")
        save(current)
        tag.onChange("later")
        save(current)
        runCurrent()
        assertEquals(1, leases)
        assertEquals(listOf("current"), writes)
    }

    @Test
    fun permissionsAreObservedEvenWhenTheCipherDoesNotChange() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val item = createSecret("id").copy(collectionIds = setOf("c"))
        val version = CipherVersion(item.accountId, item.id, 1L)
        val collection = DCollection("c", null, null, item.accountId, item.revisionDate, "c", false, false)
        val writable = VaultEditAccess(true, listOf(collection))
        val permissions = MutableStateFlow(writable)
        val form = VaultForm(scope, AddRoute.Args(initialValue = item))
        val source = object : GetCiphers {
            override fun invoke() = flowOf(listOf(item))
            override fun observeForEdit(
                accountId: String,
                id: String,
            ) = flowOf(EditSource(item, version))
        }
        val editor = form.editor(source, access = permissions)
        form.loaded(form.fields(backgroundScope))
        runCurrent()
        assertTrue(editor.state.value.canSave)
        scope.textFieldHandle("title").onChange("draft")
        for (denied in listOf(
            VaultEditAccess(true, listOf(collection.copy(readOnly = true))),
            VaultEditAccess(true, emptyList()),
            VaultEditAccess(false, listOf(collection)),
        )) {
            permissions.value = denied
            runCurrent()
            assertTrue(editor.state.value.unavailable)
            assertFalse(editor.state.value.canSave)
            permissions.value = writable
            runCurrent()
            assertTrue(editor.state.value.canSave)
            assertEquals("draft", form.capture().title)
        }
    }

    @Test
    fun localTagAndIncomingAddressAreBothPreserved() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val original = createSecret("id")
        fun source(
            value: DSecret,
            revision: Long,
        ) = EditSource(value, CipherVersion(value.accountId, value.id, revision))
        val updates = MutableStateFlow(source(original, 1L))
        val form = VaultForm(scope, AddRoute.Args(initialValue = original))
        val editor = form.editor(object : GetCiphers {
            override fun invoke() = flowOf(listOf(original))
            override fun observeForEdit(
                accountId: String,
                id: String,
            ) = updates
        })
        val fields = form.fields(backgroundScope)
        form.loaded(fields)
        runCurrent()
        fields.textFieldHandle("tag.draft").onChange("private tag")
        updates.value = source(original.copy(uris = listOf(DSecret.Uri("https://example.com"))), 2L)
        runCurrent()
        val refreshed = form.fields(backgroundScope)
        val tag = refreshed.textFieldHandle("tag.draft")
        form.loaded(refreshed)
        runCurrent()
        assertEquals("private tag", tag.sink.value.text)
        assertEquals(updates.value.value.uris, form.capture().details.stored?.uris)
        assertEquals(listOf(EditorChange("tag.draft")), editor.state.value.changes)
        assertNull(editor.state.value.review)
        assertTrue(editor.state.value.canSave)
        updates.value = source(updates.value.value.copy(tags = listOf("remote")), 3L)
        runCurrent()
        val review = assertNotNull(editor.state.value.review)
        assertEquals(listOf(EditorChange("tag.items")), review.incoming)
        assertTrue("tag" in review.rowIds)
        assertFalse(editor.state.value.canSave)
    }

    @Test
    fun metadataChangesDoNotClobberFieldsButPasskeysRequireRefresh() {
        val original = createSecret("id").copy(login = null)
        val synced = original.copy(synced = false, revisionDate = Instant.fromEpochSeconds(99L))
        assertEquals(original.editorInput(original), synced.editorInput(original))
        val passkey = DSecret.Login.Fido2Credentials(
            credentialId = "id", keyType = "public-key", keyAlgorithm = "ECDSA", keyCurve = "P-256",
            keyValue = "test", rpId = "example.com", rpName = null, counter = 0, userHandle = null,
            userName = null, userDisplayName = null, discoverable = true, creationDate = original.revisionDate,
        )
        val changed = original.copy(login = DSecret.Login(fido2Credentials = listOf(passkey)))
        assertFalse(original.editorInput(original).details == changed.editorInput(original).details)
    }

    @Test
    fun invalidAndRevertedValuesAndRowOrderAreComparedSynchronously() = runTest {
        val parent = AddStateTestScope(backgroundScope)
        val draft = DraftFieldScope(parent, backgroundScope, emptySet(), "")
        val number = draft.textFieldHandle("card.number", "123")
        val rows = draft.mutablePersistedFlow("uri.keys") { listOf("a", "b") }
        number.onChange("invalid")
        assertEquals(DraftEdits(mapOf("card.number" to "invalid")), draft.edits())
        number.setText("123")
        assertTrue(draft.edits().isEmpty())
        rows.value = rows.value.moving("a", 1)
        assertTrue(draft.edits().matches("uri.keys", listOf("b", "a")))
        rows.value = rows.value.moving("a", -1)
        assertTrue(draft.edits().isEmpty())
    }

    @Test
    fun sendInputGroupsCoverAccessAndDatesAndIgnoreServiceCounters() = runTest {
        val original = createSend()
        val args = SendAddRoute.Args(original.type, initialValue = original)
        val base = sendInput(args, original.accountId)
        val updated = original.copy(
            name = "next", notes = "note", accessCount = 3, disabled = true, hideEmail = true,
            authType = DSend.AuthType.Email, emails = listOf("a@example.com"), maxAccessCount = 2,
            text = DSend.Text("body 2", true), expirationDate = Instant.fromEpochSeconds(123L),
        )
        val next = sendInput(args, original.accountId, updated)
        val owner = MutableStateFlow(SendOwnershipData(base.accountId))
        val form = SendForm(AddStateTestScope(backgroundScope), args, owner)
        val changed = next.copy(
            accountId = "other",
            file = next.file.copy(uri = "file:///draft", name = "file", size = 42L),
        )
        form.applyChanges(base, changed)
        assertEquals(changed, form.capture())
        assertEquals(changed, form.groups.fold(base) { input, group -> group.take(input, changed) })
        form.applyChanges(changed, base)
        assertEquals(base, form.capture())
        assertEquals(base, sendInput(args, original.accountId, original.copy(accessCount = 1)))
        assertEquals(updated.emails, next.request(args.type, null).emails)
    }

    @Test
    fun accountSetupReturnsOneAnswerAndSuccessfulAuthenticationBypassesDiscard() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        var changed = true
        val guard = AccountSetupExitGuard(scope) { changed }
        val replies = mutableListOf<Boolean>()
        val exit = assertNotNull(scope.exitGuard)
        exit { replies.add(it) }
        val cancel = assertNotNull(guard.state().answerExit)
        cancel(false)
        cancel(true)
        assertEquals(listOf(false), replies)
        var nativeExits = 0
        guard.state().requestExit { nativeExits++ }
        val first = assertNotNull(guard.state().answerExit)
        first(false)
        guard.state().requestExit { nativeExits++ }
        first(true)
        assertEquals(0, nativeExits)
        assertNotNull(guard.state().answerExit)(true)
        assertEquals(1, nativeExits)
        changed = false
        exit { replies.add(it) }
        changed = true
        guard.authenticated()
        exit { replies.add(it) }
        assertEquals(listOf(false, true, true), replies)
        assertFalse(guard.state().dirty)
    }

    @Test
    fun suppliedPasswordIsPendingAndOrdinaryHintsAreClean() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val form = VaultForm(scope, AddRoute.Args(name = "Hint", password = "generated"))
        val editor = form.editor(object : GetCiphers {
            override fun invoke() = flowOf(emptyList<DSecret>())
        })
        assertTrue(editor.state.value.dirty)
        scope.textFieldHandle("login.password").setText("")
        runCurrent()
        assertFalse(editor.state.value.dirty)
    }

    @Test
    fun sendValidatesOnlyActiveInputsAndDoesNotSubmitAnInactivePassword() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val form = SendForm(scope, SendAddRoute.Args(DSend.Type.Text), MutableStateFlow(SendOwnershipData("a")))
        val validate = form.validator()
        form.title.onChange("Name")
        form.access.value = DSend.AuthType.Password.name
        assertTrue(validate(form.capture()).hasErrors)
        form.password.onChange("new")
        assertFalse(validate(form.capture()).hasErrors)
        form.access.value = DSend.AuthType.Email.name
        assertTrue(validate(form.capture()).hasErrors)
        form.emails.onChange("one@example.com")
        assertFalse(validate(form.capture()).hasErrors)
        assertNull(form.capture().request(DSend.Type.Text, null).password)
        form.limit.onChange("invalid")
        assertTrue(validate(form.capture()).hasErrors)
    }

    @Test
    fun existingPasswordCanBeKeptAndInactiveRecipientsDoNotBlockSaving() = runTest {
        val existing = createSend().copy(authType = DSend.AuthType.Password, hasPassword = true)
        val form = SendForm(
            AddStateTestScope(backgroundScope),
            SendAddRoute.Args(DSend.Type.Text, initialValue = existing),
            MutableStateFlow(SendOwnershipData("account")),
        )
        form.emails.onChange("invalid")
        val validate = form.validator()
        assertFalse(validate(form.capture()).hasErrors)
        assertTrue(form.capture().request(DSend.Type.Text, null).emails.isEmpty())
        form.access.value = DSend.AuthType.Email.name
        assertEquals("options.access.emails", validate(form.capture()).errors.single().fieldId)
    }

    @Test
    fun sendWriteRequiresTheSameActiveItemAccountAndRevision() {
        val row = BitwardenSend(
            accountId = "a", sendId = "s", accessId = "i", revisionDate = Instant.fromEpochSeconds(1L),
            service = BitwardenService(), name = "title", notes = null, accessCount = 0, password = "previous",
        )
        val expected = SendVersion(row, 3L)
        expected.verify(row, 3L, "a")
        assertFailsWith<StaleEditException> { expected.verify(null, null, "a") }
        assertFailsWith<StaleEditException> { expected.verify(row, null, "a") }
        assertFailsWith<StaleEditException> { expected.verify(row, 4L, "a") }
        assertFailsWith<StaleEditException> { expected.verify(row, 3L, "other") }
        assertFailsWith<StaleEditException> { expected.verify(row.copy(accountId = "other"), 3L, "a") }
        assertFailsWith<StaleEditException> { expected.verify(row.copy(sendId = "other"), 3L, "a") }
        val deleted = row.copy(service = row.service.copy(deleted = true))
        assertFailsWith<StaleEditException> { expected.verify(deleted, 3L, "a") }
    }
}
