@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.feature.editor

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.googleauthenticator.OtpMigrationService
import com.artemchep.keyguard.common.service.sshagent.TestSshCertificateParser
import com.artemchep.keyguard.common.service.text.impl.TextServiceImpl
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.ui.EditorItemContent
import com.artemchep.keyguard.feature.editor.ui.EditorScreenScope
import com.artemchep.keyguard.feature.filepicker.DroppedFileCopies
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.SshBookmarkRowFactory
import com.artemchep.keyguard.feature.home.vault.add.VaultForm
import com.artemchep.keyguard.feature.home.vault.add.VaultScalars
import com.artemchep.keyguard.feature.home.vault.add.openVaultList
import com.artemchep.keyguard.feature.home.vault.add.produceLoginSection
import com.artemchep.keyguard.feature.home.vault.add.produceSshKeySection
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.add.SendForm
import com.artemchep.keyguard.feature.send.add.SendOwnershipData
import com.artemchep.keyguard.feature.send.add.produceFileSection
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.test.FakeSshKeyImportService
import com.artemchep.keyguard.test.MediumDateFormatter
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import com.artemchep.keyguard.test.testCopyText
import com.artemchep.keyguard.ui.BiFlatTextField
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.rememberFieldBuffer
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.koin.compose.KoinContext
import org.koin.core.Koin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EditorFieldRefreshTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    private fun ImageComposeScene.visibleTexts() =
        mergedNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }

    @Test
    fun existingTextIsEditableOnFirstRenderAndSurvivesScrolling() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val original = createSecret("id", name = "Example", notes = "Memo")
        val form = VaultForm(scope, AddRoute.Args(initialValue = original))
        val title = scope.titleItem(form.controls, VaultScalars.title, "hint")
        val note = scope.noteItem(form.controls[VaultScalars.notes], markdown = false)
        val editor = EditorScreenScope(initialFocusRequested = true)
        val list = LazyListState()
        withScene({
            LazyColumn(state = list) {
                for (row in listOf(title, note)) {
                    item(key = row.id) {
                        with(editor) { EditorItemContent(item = row, shapeState = ShapeState.ALL) }
                    }
                }
                items(30) { Spacer(Modifier.height(100.dp)) }
            }
        }) {
            assertEquals(listOf("Example", "Memo"), visibleTexts())
            runCurrent()
            advanceTimeBy(100)
            assertEquals(listOf("Example", "Memo"), visibleTexts())
            val field = mergedNodes().single {
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == "Example"
            }
            val insert = field.config[SemanticsActions.InsertTextAtCursor].action
            assertTrue(assertNotNull(insert)(AnnotatedString("!")))
            runCurrent()
            draw()
            list.requestScrollToItem(20)
            draw()
            assertTrue(visibleTexts().isEmpty())
            list.requestScrollToItem(0)
            draw()
            assertEquals(listOf("Example!", "Memo"), visibleTexts())
        }
        assertEquals("Example!", form.capture().title)
    }

    @Test
    fun delayedTypingEchoPreservesNewerTextSelectionAndCompositionUntilACommand() {
        val remote = mutableStateOf(TextCell("ab"))
        lateinit var buffer: MutableState<TextFieldValue>
        withScene({
            val cell = remote.value
            buffer = rememberFieldBuffer(cell.text, cell.revision)
        }) {
            val latest = TextFieldValue("axyb", selection = TextRange(3), composition = TextRange(1, 3))
            buffer.value = TextFieldValue("axb", selection = TextRange(2))
            buffer.value = latest
            remote.value = TextCell("axb")
            draw()
            assertEquals(latest, buffer.value)
            remote.value = TextCell("selected", revision = 1)
            draw()
            assertEquals(TextFieldValue("selected", selection = TextRange(8)), buffer.value)
        }
    }

    @Test
    fun loginValuesAreAvailableBeforeCollectionOrProfileLookup() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val login = DSecret.Login(username = "user", password = "sample", totpUnsupported = "demo-otp")
        val args = AddRoute.Args(initialValue = createSecret("id", login = login))
        val form = VaultForm(scope, args)
        val items = scope.produceLoginSection(
            form = form,
            args = args,
            profileFlow = emptyFlow(),
            copyText = testCopyText(),
            getGravatarUrl = object : GetGravatarUrl {
                override fun invoke(email: String) = error("Unexpected lookup")
            },
            otpMigrationService = object : OtpMigrationService {
                override fun handler(uri: String) = null

                override fun parse(uri: String) = error("Unexpected scan")
            },
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        )
        val username = items.filterIsInstance<EditorItem.Username>().single().state.value.value
        val password = items.filterIsInstance<EditorItem.Password>().single().state.value
        val totp = items.filterIsInstance<EditorItem.Totp>().single().state.value.value
        assertEquals("user", username.text)
        assertEquals("sample", password.text)
        assertEquals("demo-otp", totp.text)
        assertNotNull(username.onChange)("edited")
        assertEquals("edited", form.capture().username)
    }

    @Test
    fun sshCertificateAndBookmarkAreEditableBeforeValidation() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val bookmark = DSecret.SshKey.Bookmark("server", "ssh://example.org")
        val key = DSecret.SshKey(certificate = "certificate", bookmarks = listOf(bookmark))
        val original = createSecret("item", type = DSecret.Type.SshKey).copy(sshKey = key)
        val files = FileServiceImpl()
        val section = scope.produceSshKeySection(
            args = AddRoute.Args(initialValue = original),
            textService = TextServiceImpl(files),
            fileService = files,
            sshKeyImportService = FakeSshKeyImportService(),
            sshCertificateParser = TestSshCertificateParser,
            dateFormatter = MediumDateFormatter,
            showMessage = RecordingShowMessage(),
            filePickerIntentSink = EventFlow(),
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        )
        val certificate = section.items.filterIsInstance<EditorItem.Text>().single().state.value.value
        assertEquals(key.certificate, certificate.text)
        assertNotNull(certificate.onChange)("edited")
        assertEquals("edited", section.capture().certificate)
        val row = with(SshBookmarkRowFactory()) { scope.bind("bookmark", bookmark) }
        val url = row.item.state.value.text
        assertEquals(bookmark.url, url.text)
        assertNotNull(url.onChange)("ssh://other.example.org")
        assertEquals("ssh://other.example.org", row.read()?.url)
    }

    @Test
    fun sendAttachmentReplacementGetsANewBufferEvenAtTheSameRevision() = runTest {
        val scope = object : RememberStateFlowScope by AddStateTestScope(backgroundScope) {
            override val context = LeContext()
        }
        val original = createSend().copy(type = DSend.Type.File, file = DSend.File("id", "stored.txt"))
        val args = SendAddRoute.Args(DSend.Type.File, initialValue = original)
        val form = SendForm(scope, args, MutableStateFlow(SendOwnershipData("account")))
        val files = DroppedFileCopies {}
        val stored = scope.produceFileSection(form, args, EventFlow(), files).single()
        val replacement = scope.produceFileSection(form, args.copy(initialValue = null), EventFlow(), files).single()
        assertEquals(stored.id, replacement.id)
        val row = mutableStateOf(stored)
        val editor = EditorScreenScope(initialFocusRequested = true)
        val messages = module { single<ShowMessage> { RecordingShowMessage() } }
        // A KoinApplication would make this fixture a graph root for the entire test module.
        val koin = Koin().apply { loadModules(listOf(messages)) }
        try {
            withScene({
                KoinContext(koin) {
                    with(editor) { EditorItemContent(item = row.value, shapeState = ShapeState.ALL) }
                }
            }) {
                assertEquals(listOf("stored.txt"), visibleTexts())
                row.value = replacement
                draw()
                runCurrent()
                draw()
                assertEquals(listOf(""), visibleTexts())
            }
        } finally {
            koin.close()
        }
    }

    @Test
    fun mountedFieldEditsTheRemoteValueAfterARefreshOfTheSameRow() = runTest {
        val field = DSecret.Field(
            name = "Name",
            value = "old",
            type = DSecret.Field.Type.Text,
            elementId = ElementId("A"),
        )
        val fixture = openVaultList(createSecret("id").copy(fields = listOf(field)))
        val rowId = fixture.items.single().id
        val model = mutableStateOf(fixture.text(0))
        fixture.sync(field.copy(value = "remote"))
        runCurrent()
        assertEquals(rowId, fixture.items.single().id)
        val refreshed = fixture.text(0)
        withScene({
            key(rowId) {
                BiFlatTextField(label = TextFieldModel(text = "Name", onChange = {}), value = model.value)
            }
        }) {
            fun value(text: String) = mergedNodes().single {
                it.config.getOrNull(SemanticsProperties.EditableText)?.text == text
            }
            advanceTimeBy(100)
            value("old")
            model.value = refreshed
            advanceTimeBy(400)
            val insert = value("remote").config[SemanticsActions.InsertTextAtCursor].action
            assertTrue(assertNotNull(insert)(AnnotatedString("!")))
            advanceTimeBy(100)
        }
        runCurrent()
        assertEquals("remote!", fixture.fields.single().value)
    }
}
