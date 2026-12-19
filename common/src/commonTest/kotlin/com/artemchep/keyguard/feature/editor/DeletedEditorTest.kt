package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.SendVersion
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.VaultEditAccess
import com.artemchep.keyguard.feature.home.vault.add.VaultForm
import com.artemchep.keyguard.feature.home.vault.add.editorInput
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.add.SendDate
import com.artemchep.keyguard.feature.send.add.SendFields
import com.artemchep.keyguard.feature.send.add.SendForm
import com.artemchep.keyguard.feature.send.add.SendOwnershipData
import com.artemchep.keyguard.feature.send.add.sendChecks
import com.artemchep.keyguard.feature.send.add.sendInput
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.editor_copy_item
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class DeletedEditorTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    private val item = createSecret("item")
    private val version = CipherVersion(item.accountId, item.id, 1)
    private val updates = MutableStateFlow<EditSource<DSecret, CipherVersion>?>(EditSource(item, version))
    private val ciphers = object : GetCiphers {
        override fun invoke() = flowOf(listOf(item))
        override fun observeForEdit(
            accountId: String,
            id: String,
        ) = updates
    }

    @Test
    fun copyButtonAndShortcutAskBeforeCreating() = runTest {
        val base = AddStateTestScope(backgroundScope)
        val screen = object : RememberStateFlowScope by base {
            override fun action(block: suspend () -> Unit) {
                screenScope.launch { block() }
            }
        }
        var submissions = 0
        val action = screen.saveAction(
            EditorState(canSubmit = true, deleted = DeletedItem(item.accountId, item.id, null)),
            true,
            ConfirmationRouteFactoryDefault,
            Res.string.editor_copy_item,
        ) { submissions++ }
        fun answer(result: ConfirmationResult) {
            assertNotNull(action)()
            runCurrent()
            val intent = base.intents.last() as NavigationIntent.NavigateToRoute

            @Suppress("UNCHECKED_CAST")
            val receiver = intent.route as RouteResultReceiver<ConfirmationResult>
            receiver.resultTransmitter(result)
        }
        answer(ConfirmationResult.Deny)
        assertEquals(0, submissions)
        answer(ConfirmationResult.Confirm(emptyMap()))
        assertEquals(1, submissions)
    }

    @Test
    fun onlyAnExplicitCurrentCopyCanSaveTheValidatedDraftOnce() = runTest {
        val screen = AddStateTestScope(backgroundScope)
        val form = VaultForm(screen, AddRoute.Args(initialValue = item))
        val editor = form.editor(ciphers)
        form.loaded(form.fields(backgroundScope))
        runCurrent()
        form.title.onChange("Draft")
        updates.value = null
        runCurrent()
        val old = assertNotNull(editor.state.value.deleted)
        val writes = mutableListOf<String>()
        var leases = 0
        fun submit(deleted: DeletedItem?) = editor.submit(
            lease = {
                leases++
                {}
            },
            copy = deleted,
            capture = { Unit },
            write = { input, expected, _ ->
                assertNull(expected)
                writes += input.title
                listOf("new")
            },
            onSaved = { _, _ -> },
        )
        submit(null)
        updates.value = EditSource(item, version.copy(counter = 2))
        runCurrent()
        submit(old)
        assertNull(editor.state.value.deleted)
        assertTrue(editor.state.value.canSave)
        updates.value = null
        runCurrent()
        submit(old)
        assertEquals(0, leases)
        val current = assertNotNull(editor.state.value.deleted)
        form.title.onChange("")
        submit(current)
        assertNotNull(editor.state.value.validationDialog).dismiss()
        assertEquals(0, leases)
        form.title.onChange("Saved as new")
        submit(current)
        submit(current)
        runCurrent()
        assertEquals(1, leases)
        assertEquals(listOf("Saved as new"), writes)
        assertFalse(editor.state.value.dirty)
    }

    @Test
    fun absenceAndLostAccessCannotAuthorizeAnExport() = runTest {
        updates.value = null
        val access = MutableStateFlow(VaultEditAccess(true, emptyList()))
        val form = VaultForm(AddStateTestScope(backgroundScope), AddRoute.Args(initialValue = item))
        val editor = form.editor(ciphers, access = access)
        form.loaded(form.fields(backgroundScope))
        runCurrent()
        assertTrue(editor.state.value.unavailable)
        assertNull(editor.state.value.deleted)
        updates.value = EditSource(item, version)
        runCurrent()
        updates.value = EditSource(item.copy(deletedDate = item.revisionDate), version.copy(counter = 2))
        runCurrent()
        assertEquals(2L, editor.state.value.deleted?.revision)
        access.value = VaultEditAccess(true, emptyList(), emptySet())
        runCurrent()
        assertNull(editor.state.value.deleted)
        assertTrue(editor.state.value.unavailable)
        access.value = VaultEditAccess(true, emptyList())
        runCurrent()
        assertNull(editor.state.value.deleted)
        updates.value = EditSource(item, version)
        runCurrent()
        updates.value = EditSource(item.copy(reprompt = true), version.copy(counter = 3))
        runCurrent()
        updates.value = null
        runCurrent()
        assertNull(editor.state.value.deleted)
    }

    @Test
    fun newCipherDoesNotReferenceFilesBelongingToTheDeletedOriginal() {
        val original = item.copy(attachments = listOf(DSecret.Attachment.Local("old", "uri", "file")))
        val uri = leParseUri("file:///new")
        val section = CreateRequest(
            now = item.revisionDate,
            attachments = persistentListOf(
                CreateRequest.Attachment.Remote("remote", "stored"),
                CreateRequest.Attachment.Local("old", uri, "pending"),
                CreateRequest.Attachment.Local("new", uri, "selected"),
            ),
        )
        val target = DeletedItem(item.accountId, item.id, null)
        val output = original.editorInput(original).request(section, null, deleted = target)
        assertEquals(target, output.copyOfDeleted)
        assertNull(output.expectedVersion)
        assertEquals(listOf("new"), output.attachments.map { it.id })
    }

    @Test
    fun copiedSendRequiresFutureDatesWhileTheOriginalMayStayExpired() = runTest {
        val past = Instant.fromEpochSeconds(1_600_000_000L)
        val send = createSend(expirationDate = past).copy(deletedDate = past)
        val args = SendAddRoute.Args(send.type, initialValue = send)
        val input = sendInput(args, send.accountId)
        var copying = false
        val checks = AddStateTestScope(backgroundScope).sendChecks(args, copying = { copying }) { false }
        assertTrue(checks(input).isEmpty())
        copying = true
        val issues = checks(input)
        assertEquals(listOf(SendFields.deletionId, SendFields.expirationId), issues.map { it.fieldId })
        assertTrue(issues.all { it.message == "editor_send_future_date" })
        val renewed = input.copy(deletion = SendDate(7.days, null))
        assertEquals(SendFields.expirationId, checks(renewed).single().fieldId)
        assertTrue(checks(renewed.copy(expiration = SendDate(Duration.INFINITE, null))).isEmpty())
        assertTrue(checks(renewed.copy(expiration = SendDate(1.days, null))).isEmpty())
        val tooLate = renewed.copy(expiration = SendDate(8.days, null))
        assertEquals("editor_expiration_after_deletion", checks(tooLate).single().message)
    }

    @Test
    fun fileSendRequiresAReplacementFileAndPasswordOnlyWhileCopying() = runTest {
        val send = createSend(type = DSend.Type.File, file = DSend.File("id", "old")).copy(
            authType = DSend.AuthType.Password,
            hasPassword = true,
        )
        val stored = BitwardenSend(
            accountId = send.accountId, sendId = send.id, accessId = send.accessId,
            revisionDate = send.revisionDate, service = BitwardenService(), name = send.name,
            notes = null, accessCount = 0, password = "existing",
        )
        val source = MutableStateFlow<EditSource<DSend, SendVersion>?>(EditSource(send, SendVersion(stored, 0L)))
        val form = SendForm(
            AddStateTestScope(backgroundScope),
            SendAddRoute.Args(send.type, initialValue = send),
            MutableStateFlow(SendOwnershipData(send.accountId)),
        )
        val editor = form.editor(object : GetSends {
            override fun invoke() = flowOf(listOf(send))
            override fun observeForEdit(
                accountId: String,
                id: String,
            ) = source
        })
        runCurrent()
        assertTrue(editor.state.value.canSave)
        source.value = null
        runCurrent()
        assertNotNull(editor.state.value.deleted)
        assertEquals(2, editor.state.value.validation.errors.size)
        form.password.onChange("new value")
        form.fileUri.value = "file:///replacement"
        form.fileName.onChange("replacement")
        runCurrent()
        assertFalse(editor.state.value.validation.hasErrors)
        source.value = EditSource(send, SendVersion(stored, 1L))
        runCurrent()
        assertNull(editor.state.value.deleted)
        assertEquals("editor_send_file_restored", editor.state.value.validation.errors.single().message)
        form.fileUri.value = null
        form.fileName.onChange("")
        runCurrent()
        assertTrue(editor.state.value.canSave)
    }
}
