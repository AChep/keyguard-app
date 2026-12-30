package com.artemchep.keyguard.common.service.browser

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentFields
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPrivateKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPublicKeyArmored
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.add.initialItem
import com.artemchep.keyguard.feature.home.vault.add.withReceivedEditor
import com.artemchep.keyguard.feature.home.vault.screen.ReleaseReturnedReview
import com.artemchep.keyguard.feature.navigation.ExitPrompt
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.requestExit
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.feature.sharing.ShareProtocol
import com.artemchep.keyguard.feature.sharing.WebManifest
import com.artemchep.keyguard.feature.sharing.WebTransfer
import com.artemchep.keyguard.platform.leParseUri
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenEnvironmentFieldCodec
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenTransportFields
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.createTestCipherCodec
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture
import com.artemchep.keyguard.provider.keyguard.transport.RelayCodec
import com.artemchep.keyguard.provider.keyguard.transport.RelayWire
import com.artemchep.keyguard.provider.keyguard.transport.TestRelay
import com.artemchep.keyguard.provider.nativeaccount.NativeWritersHarness
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.transport.TestRelayWire
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal suspend fun ItemReceive.await(stage: ReceiveStage) = state.first {
    assertTrue(stage == ReceiveStage.FAILED || it.stage != ReceiveStage.FAILED, "Ended while waiting for $stage")
    it.stage == stage
}

class ItemReceiveTest {
    @Test
    fun clipboardErrorsAreRecoverableAndCopiesAreConcealed() {
        val clipboard = object : ClipboardService {
            override fun setPrimaryClip(
                value: String,
                concealed: Boolean,
            ) {
                assertTrue(concealed)
                if (value == "busy") error("Clipboard busy")
            }

            override fun clearPrimaryClip() = error("Unexpected clear")

            override fun hasCopyNotification() = false
        }
        assertFalse(clipboard.trySetPrimaryClip("busy", concealed = true))
        assertTrue(clipboard.trySetPrimaryClip("retry", concealed = true))
    }

    @Test
    fun lockClearsTheResultBeforeTheSocketFinishesClosing() {
        val closing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        exchange(afterReceive = {
            closing.complete(Unit)
            withContext(NonCancellable) { release.await() }
        }) { receiver, wire, vault ->
            try {
                wire.complete(receiver, vault)
                closing.await()
                receiver.toggle(0)
                vault.lock()
                val cleared = withTimeout(1_000) { receiver.await(ReceiveStage.CLEARED) }
                assertTrue(cleared.fields.isEmpty() && cleared.files.isEmpty())
            } finally {
                release.complete(Unit)
            }
        }
    }

    @Test
    fun leavingTheScreenRevokesAndWipesBeforeSocketTeardownFinishes() {
        val closing = CompletableDeferred<CoroutineScope>()
        val release = CompletableDeferred<Unit>()
        exchange(afterReceive = { screen ->
            closing.complete(screen)
            withContext(NonCancellable) { release.await() }
        }) { receiver, wire, vault ->
            try {
                wire.complete(receiver, vault)
                val screen = closing.await()
                val bytes = assertNotNull(receiver.current()).files.single()
                val review = assertNotNull(receiver.beginReview())
                screen.cancel()
                assertFalse(review.live)
                withTimeout(1_000) { receiver.await(ReceiveStage.CLEARED) }
                assertContentEquals(byteArrayOf(0), bytes)
                assertNull(receiver.attachment(0))
            } finally {
                release.complete(Unit)
            }
        }
    }

    @Test
    fun firstChunkOfALargeManifestStartsIndeterminateProgress() = exchange { receiver, wire, _ ->
        wire.start(receiver)
        val data = WebManifest(listOf(WebManifest.Field("Note", "a".repeat(20_000))), emptyList()).encode()
        WebTransfer().send(data, emptyList(), { packet, expected ->
            wire.incoming.send(packet.copyOf())
            if (packet[0] == 0.toByte() && expected == null) {
                val state = receiver.await(ReceiveStage.RECEIVING)
                assertNull(state.progress)
                assertTrue(state.fields.isEmpty())
            }
        }) { _, _ -> }
        receiver.await(ReceiveStage.RECEIVED)
    }

    @Test
    fun wrongDigitsEndTheSession() = exchange { receiver, wire, _ ->
        receiver.await(ReceiveStage.CODE)
        receiver.verify("000001")
        receiver.await(ReceiveStage.FAILED)
        assertFalse(ShareMessage.Verified in wire.sent)
    }

    @Test
    fun cannotSkipLocalVerification() = exchange { receiver, wire, _ ->
        receiver.await(ReceiveStage.CODE)
        wire.send(ShareMessage.Ready)
        receiver.await(ReceiveStage.FAILED)
        assertFalse(ShareMessage.Verified in wire.sent)
    }

    @Test
    fun noPartialResultsOrReceiptForACorruptFile() = exchange { receiver, wire, _ ->
        wire.start(receiver)
        wire.manifest("0".repeat(64))
        wire.packet(1, byteArrayOf(3))
        val failed = receiver.await(ReceiveStage.FAILED)
        assertTrue(failed.files.isEmpty() && failed.fields.isEmpty())
        assertFalse(ShareMessage.Received in wire.sent)
        assertNull(receiver.attachment(0))
    }

    @Test
    fun lockDuringTransferDropsEverything() = exchange { receiver, wire, vault ->
        wire.start(receiver)
        wire.manifest(vault.crypto.hashSha256(byteArrayOf(3)).toHexString())
        receiver.await(ReceiveStage.RECEIVING)
        vault.lock()
        receiver.await(ReceiveStage.FAILED)
        assertFalse(ShareMessage.Received in wire.sent)
        assertNull(receiver.attachment(0))
    }

    @Test
    fun senderCanCancelWhileReceiverIsEnteringTheCode() = exchange { receiver, wire, _ ->
        receiver.await(ReceiveStage.CODE)
        wire.send(ShareMessage.End)
        receiver.await(ReceiveStage.FAILED)
        receiver.verify("025816")
        assertFalse(ShareMessage.Verified in wire.sent)
    }
}

class ItemReceiveResultTest {
    @Test
    fun longAndDuplicateFilenamesKeepTheirActualExtension() = exchange { receiver, wire, vault ->
        wire.start(receiver)
        val name = "A".repeat(500) + "\u202E.pdf"
        val file = WebManifest.FileInfo(name, 0, vault.crypto.hashSha256(byteArrayOf()).toHexString())
        val formatted = WebManifest.FileInfo("report.p\u200Bdf", 0, file.sha256)
        val data = WebManifest(emptyList(), listOf(file, file, formatted)).encode()
        wire.send(ShareMessage.TransferStart(data.size))
        wire.packet(0, data)
        wire.send(ShareMessage.Finish)
        val state = receiver.await(ReceiveStage.RECEIVED)
        assertTrue(state.fields.isEmpty())
        val names = state.files.map { it.name }
        assertEquals(3, names.distinct().size)
        assertTrue(names.take(2).all { it.endsWith(".pdf") && '\u202E' !in it && it.length < 255 })
        assertEquals("report.p_df", names.last())
    }

    @Test
    fun truncationCannotTurnAnUnrecognizedSuffixIntoADifferentFileType() = exchange { receiver, wire, vault ->
        val suffix = ".pdf" + "x".repeat(33)
        val names = listOf("a".repeat(196) + suffix, "ä".repeat(98) + suffix, "keep" + suffix)
        val hash = vault.crypto.hashSha256(byteArrayOf()).toHexString()
        val files = names.map { WebManifest.FileInfo(it, 0, hash) }
        wire.deliver(receiver, WebManifest(emptyList(), files))
        val safe = receiver.state.value.files.map { it.name }
        assertTrue(safe.take(2).all { it.endsWith(".bin") && it.encodeToByteArray().size <= 200 })
        assertEquals(names.last(), safe.last())
        val review = assertNotNull(receiver.beginReview())
        assertEquals(safe, assertNotNull(review.initialItem("Name", "Field")).files.map { it.name })
    }

    @Test
    fun retirementImmediatelyMakesEveryActionUnavailable() = exchange { receiver, wire, vault ->
        wire.complete(receiver, vault)
        receiver.toggle(0)
        assertEquals("secret", receiver.state.value.fields.single().revealed)
        vault.retire()
        receiver.copy(0)
        assertNull(receiver.attachment(0))
        assertTrue(receiver.state.value.fields.isEmpty())
    }

    @Test
    fun hidingAndClearingMakeARevealedValueUnavailable() = exchange { receiver, wire, vault ->
        wire.complete(receiver, vault)
        val fileName = receiver.state.value.files.single().name
        receiver.toggle(0)
        assertEquals(fileName, receiver.state.value.files.single().name)
        receiver.mask()
        assertNull(receiver.state.value.fields.single().revealed)
        assertEquals(fileName, receiver.state.value.files.single().name)
        receiver.toggle(0)
        receiver.close()
        receiver.copy(0)
        assertEquals(ReceiveStage.CLEARED, receiver.state.value.stage)
        assertTrue(receiver.state.value.fields.isEmpty())
        assertTrue(receiver.state.value.files.isEmpty())
        assertNull(receiver.attachment(0))
    }
}

class ItemReceiveCommitTest {
    @Test
    fun textFieldsCannotCreateTagsOrLinksOnBitwardenSync() = exchange { receiver, wire, vault ->
        val fields = listOf(
            WebManifest.Field("Tag", "custom", "custom.text"),
            WebManifest.Field("Tag", "private", "custom.hidden"),
            WebManifest.Field(
                "keyguard.link.1",
                "keyguard://cipher/22ad430a-8c99-47a2-9c9a-91ef6871ac42",
                "custom.text",
            ),
        )
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        withReceivedEditor(receiver, vault) { state, store, _ ->
            assertNotNull(state.onSave)()
            receiver.await(ReceiveStage.CLEARED)
            val saved = store.rows().single().data_
            val decoded = BitwardenTransportFields.decode(saved.type, saved.fields, null)
            assertTrue(decoded.tags.isEmpty() && decoded.links.isEmpty())
            assertEquals(fields.map { it.value }, decoded.fields.map { it.value })
            assertEquals("Tag", decoded.fields[1].name)
        }
    }

    @Test
    fun permissionLostDuringStagingRollsBackTheEntireSave() = exchange { receiver, wire, vault ->
        wire.complete(receiver, vault)
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        val file = item.files.single().identity
        val received = CreateRequest.Attachment.Local(file.id, file.uri, "one.bin", file.size)
        val picked = CreateRequest.Attachment.Local("picked", leParseUri("file:///picked"), "picked.bin")
        val request = item.prepareSave(review, AddCipherFixture.request(received, picked), AccountType.BITWARDEN)
        AddCipherFixture().use { store ->
            store.uploads.beforeStage = { vault.canWrite.value = false }
            assertFails { store.save(mapOf(null to request)) }
            assertTrue(store.rows().isEmpty() && store.uploads.existingPaths.isEmpty())
            assertEquals(2, store.uploads.stagedPaths.size)
            assertEquals(store.uploads.stagedPaths, store.uploads.deletedPaths)
        }
    }

    @Test
    fun textOnlySaveRechecksOwnershipAfterWaitingForTheDatabase() = exchange { receiver, wire, _ ->
        wire.deliver(receiver, WebManifest(listOf(WebManifest.Field("Name", "value")), emptyList()))
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        val request = item.prepareSave(review, AddCipherFixture.request(), AccountType.BITWARDEN)
        AddCipherFixture().use { store ->
            store.beforeMutation = { review.close() }
            assertFails { store.save(mapOf(null to request)) }
            assertTrue(store.rows().isEmpty())
            var folders = 0
            store.createFolders = {
                folders++
                listOf("folder")
            }
            val withFolder = request.copy(ownership2 = request.ownership2!!.copy(folder = FolderInfo.New("Inbox")))
            assertFails { store.save(mapOf(null to withFolder)) }
            assertEquals(0, folders)
        }
    }

    @Test
    fun nativeAccountKeepsEnvironmentTransportFieldsAsLiteralText() = exchange { receiver, wire, _ ->
        val fields = BitwardenEnvironmentFieldCodec.encode(BitwardenCipher.Environment()).map {
            WebManifest.Field(checkNotNull(it.name), checkNotNull(it.value))
        }
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        val store = NativeWritersHarness()
        val request = store.created(noteRow("Received note")).copy(fields = item.fields.toPersistentList())
        val prepared = item.prepareSave(review, request, AccountType.NATIVE)
        val saved = store.secretOf(store.save(null, prepared))
        assertEquals(DSecret.Type.SecureNote, saved.type)
        assertEquals(fields.map { it.value }, saved.fields.map { it.value })
    }

    @Test
    fun nativeAccountKeepsConcealedValuesOutOfLegacyGpgFields() = exchange { receiver, wire, _ ->
        val fields = listOf(
            WebManifest.Field("Before rename", "sensitive"),
            WebManifest.Field(GpgAgentFields.PRIVATE_KEY_ARMORED, "private"),
            WebManifest.Field(GpgAgentFields.FINGERPRINT, "1234abcd"),
            WebManifest.Field("Unrelated", "literal"),
        )
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        val edited = item.fields.map { field ->
            if (field.name == "Before rename") field.copy(name = GpgAgentFields.PUBLIC_KEY_ARMORED) else field
        }
        val store = NativeWritersHarness()
        val request = store.created(noteRow("Received note")).copy(fields = edited.toPersistentList())
        val prepared = item.prepareSave(review, request, AccountType.NATIVE)
        val saved = store.secretOf(store.save(null, prepared))
        assertNull(saved.getGpgAgentPublicKeyArmored())
        assertNull(saved.getGpgAgentPrivateKeyArmored())
        assertNull(saved.getGpgAgentFingerprint())
        assertTrue(saved.fields.all { it.type == DSecret.Field.Type.Hidden })
        assertEquals(fields.map { it.value }, saved.fields.map { it.value })
        assertEquals("Unrelated", saved.fields.last().name)
    }

    @Test
    fun customCardFieldsCannotFillEmptyKeePassCardSlots() = exchange { receiver, wire, _ ->
        val labels = listOf("Holder", "Number", "CVV", "Card Type", "Cardholder Name", "Expiration Year")
        val fields = listOf(WebManifest.Field("Month", "09", "card.exp.month")) +
            labels.map { WebManifest.Field(it, "literal") }
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        val request = AddCipherFixture.request().copy(type = item.type, fields = item.fields.toPersistentList())
        val prepared = item.prepareSave(review, request, AccountType.KEEPASS)
        assertEquals(labels.map { "# $it" }, prepared.fields.map { it.name })
    }

    @Test
    fun hiddenLabelsCannotTurnIntoKeePassNotesOrMetadataOnSync() = exchange { receiver, wire, _ ->
        val fields = listOf(
            WebManifest.Field("Before rename", "private"),
            WebManifest.Field("Authentication Re-Prompt", "Password"),
            WebManifest.Field("Soft-Deleted Date", "2025-01-01T00:00:00Z"),
            WebManifest.Field("gpg_privateKeyArmored", "private"),
            WebManifest.Field("gpg_publicKeyArmored", "public"),
            WebManifest.Field("gpg_fingerprint", "fingerprint"),
            WebManifest.Field("environment_json", """{"version":1,"variables":[]}"""),
            WebManifest.Field("Literal", "linkedId|Login_Password|literal|text", "custom.text"),
            WebManifest.Field("Unrelated", "extra"),
        )
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        val edited = item.fields.map { field ->
            when (field.name) {
                "Before rename" -> field.copy(name = "Notes")
                "Literal" -> field.copy(name = "Renamed")
                else -> field
            }
        }
        val original = AddCipherFixture.request().copy(fields = edited.toPersistentList())
        assertEquals(original.fields, item.prepareSave(review, original, AccountType.BITWARDEN).fields)
        val request = item.prepareSave(review, original, AccountType.KEEPASS)
        AddCipherFixture().use { store ->
            store.save(mapOf(null to request))
            val local = store.rows().single().data_
            val codec = createTestCipherCodec()
            val encoded = codec.encode(local, null, emptyMap())
            val saved = codec.decode(
                accountId = local.accountId,
                folderId = null,
                cipherId = local.cipherId,
                remote = encoded.entry,
                local = null,
                revisionDate = local.revisionDate,
                binaries = encoded.binaryAdditions,
            ).toDomain(UploadTestPasswordStrength)
            assertTrue(saved.notes.isNullOrEmpty())
            assertNull(saved.deletedDate)
            assertFalse(saved.reprompt)
            assertEquals(DSecret.Type.SecureNote, saved.type)
            assertEquals(fields.map { it.value }, saved.fields.map { it.value })
            assertTrue(saved.fields.none { it.name?.startsWith("gpg_") == true })
            assertEquals("Unrelated", saved.fields.last().name)
            assertTrue(saved.fields.all { it.type == DSecret.Field.Type.Hidden })
        }
    }

    @Test
    fun customLoginFieldsCannotBecomeKeePassPasskeys() = exchange { receiver, wire, _ ->
        val fields = listOf(
            WebManifest.Field("Login", "user", "login.username"),
            WebManifest.Field("FIDO2 Credentials Blob #1", "literal", "custom.hidden"),
            WebManifest.Field("Other", "arbitrary", "custom.text"),
        )
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        val request = AddCipherFixture.request().copy(type = item.type, fields = item.fields.toPersistentList())
        val saved = item.prepareSave(review, request, AccountType.KEEPASS)
        assertEquals(DSecret.Type.Login, saved.type)
        assertEquals(listOf("# FIDO2 Credentials Blob #1", "Other"), saved.fields.map { it.name })
        assertEquals(item.fields.last(), saved.fields.last())
    }
}

class ItemReceiveReviewTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun backBeforeTheFirstEditorFrameAllowsAnotherReview() = exchange { receiver, wire, vault ->
        wire.complete(receiver, vault)
        val top = mutableStateOf(true)
        ImageComposeScene(width = 10, height = 10, density = Density(1f)) {
            ReleaseReturnedReview(receiver, top.value)
        }.use { scene ->
            scene.render(0L).close()
            val first = assertNotNull(receiver.beginReview())
            top.value = false
            top.value = true
            repeat(3) { scene.render((it + 1L) * 16_000_000L).close() }
            assertFalse(first.live)
            val second = assertNotNull(receiver.beginReview())
            top.value = false
            repeat(3) { scene.render((it + 4L) * 16_000_000L).close() }
            assertTrue(second.live)
            second.close()
        }
    }

    @Test
    fun teardownFailureCannotRetractADeliveredItem() {
        val release = CompletableDeferred<Unit>()
        val failed = CompletableDeferred<Unit>()
        exchange(afterReceive = {
            release.await()
            failed.complete(Unit)
            error("Socket shutdown failed")
        }) { receiver, wire, vault ->
            wire.complete(receiver, vault)
            release.complete(Unit)
            failed.await()
            yield()
            assertEquals(ReceiveStage.RECEIVED, receiver.state.value.stage)
            assertContentEquals(byteArrayOf(3), receiver.attachment(0))
        }
    }

    @Test
    fun largestUntypedSelectionKeepsRepeatedLabelsAndLiteralValues() = exchange { receiver, wire, vault ->
        val fields = List(WebTransfer.MAX_FIELDS) { index ->
            val text = when (index) {
                0 -> ""
                1 -> "  "
                2 -> "a\nb"
                else -> index.toString()
            }
            WebManifest.Field("X", text)
        }
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        withReceivedEditor(receiver, vault) { state, store, _ ->
            assertEquals(fields.size, state.items.filterIsInstance<EditorItem.CustomField>().size)
            assertNotNull(state.onSave)()
            receiver.await(ReceiveStage.CLEARED)
            val saved = store.rows().single().data_.toDomain(UploadTestPasswordStrength)
            assertEquals(fields.map { it.value }, saved.fields.map { it.value })
            assertTrue(saved.fields.all { it.name == "X" && it.type == DSecret.Field.Type.Hidden })
        }
    }

    @Test
    fun filesAloneMakeANoteWithDistinctNamesAndIntactEmptyFiles() = exchange { receiver, wire, vault ->
        val files = wire.deliverFiles(receiver, vault)
        val names = receiver.state.value.files.map { it.name }
        assertEquals(files.size, names.distinct().size)
        withReceivedEditor(receiver, vault) { state, store, _ ->
            assertEquals(files.size, state.items.filterIsInstance<EditorItem.Attachment>().size)
            assertNotNull(state.onSave)()
            receiver.await(ReceiveStage.CLEARED)
            val stored = store.rows().single().data_.toDomain(UploadTestPasswordStrength)
            assertEquals(DSecret.Type.SecureNote, stored.type)
            assertEquals(names, stored.attachments.map { (it as DSecret.Attachment.Local).fileName })
            assertEquals(files.size, store.uploads.stagedContents.size)
            files.forEachIndexed { index, bytes -> assertContentEquals(bytes, store.uploads.stagedContents[index]) }
        }
    }

    @Test
    fun removingAndReorderingFilesKeepsEachSourceAndRollsBackOnFailure() = exchange { receiver, wire, vault ->
        val files = wire.deliverFiles(receiver, vault)
        val review = assertNotNull(receiver.beginReview())
        val item = assertNotNull(review.initialItem("Name", "Field"))
        fun renamed(index: Int): CreateRequest.Attachment.Local {
            val file = item.files[index].identity
            return CreateRequest.Attachment.Local(file.id, file.uri, "part-$index.bin", file.size)
        }
        val picked = CreateRequest.Attachment.Local("picked", leParseUri("file:///picked"), "picked.bin")
        val request = item.prepareSave(
            review,
            AddCipherFixture.request(renamed(2), picked, renamed(1)),
            AccountType.BITWARDEN,
        )
        AddCipherFixture().use { store ->
            store.uploads.beforeStage = { error("Read failed") }
            assertFails { store.save(mapOf(null to request)) }
            assertTrue(store.rows().isEmpty() && store.uploads.existingPaths.isEmpty())
            assertEquals(store.uploads.stagedPaths, store.uploads.deletedPaths)
            assertContentEquals(files[2], store.uploads.stagedContents.single())
            assertTrue(review.live)
        }
        AddCipherFixture().use { store ->
            store.save(mapOf(null to request))
            val saved = store.rows().single().data_
            assertFalse(saved.attachments.any { it.url?.startsWith("keyguard-received:") == true })
            val names = saved.toDomain(UploadTestPasswordStrength).attachments.map {
                (it as DSecret.Attachment.Local).fileName
            }
            assertEquals(listOf("part-2.bin", "picked.bin", "part-1.bin"), names)
            assertEquals(listOf(picked.uri.toString()), store.uploads.stagedSources)
            val contents = store.uploads.stagedContents
            assertEquals(2, contents.size)
            assertContentEquals(files[2], contents[0])
            assertContentEquals(files[1], contents[1])
        }
        review.close()
    }

    @Test
    fun uriIsSavedWithMatchingOffAndDuplicateLabelsNeverReplaceThePassword() = exchange { receiver, wire, vault ->
        val fields = listOf(
            WebManifest.Field("Nom", "Example", "title"),
            WebManifest.Field("X", "alice@example.com", "login.username"),
            WebManifest.Field("X", "password", "login.password"),
            WebManifest.Field("X", "https://example.com", "login.uri"),
            WebManifest.Field("X", "extra", "custom.hidden"),
            WebManifest.Field("X", "value", "custom.text"),
        )
        wire.deliver(receiver, WebManifest(fields, emptyList()))
        withReceivedEditor(receiver, vault) { state, store, _ ->
            assertNotNull(state.onSave)()
            receiver.await(ReceiveStage.CLEARED)
            val stored = store.rows().single().data_.toDomain(UploadTestPasswordStrength)
            assertEquals("Example", stored.name)
            assertEquals("alice@example.com", stored.login?.username)
            assertEquals("password", stored.login?.password)
            assertEquals(DSecret.Uri.MatchType.Never, stored.uris.single().match)
            assertEquals(listOf("extra", "value"), stored.fields.map { it.value })
            assertEquals(listOf(DSecret.Field.Type.Hidden, DSecret.Field.Type.Text), stored.fields.map { it.type })
        }
    }

    @Test
    fun lockingClosesADirtyEditorAndBlocksStaleSave() = exchange { receiver, wire, vault ->
        wire.complete(receiver, vault)
        withReceivedEditor(receiver, vault) { state, store, scope ->
            val title = state.items.filterIsInstance<EditorItem.Title>().single().state.value
            assertNotNull(title.onChange)("Unsaved")
            val prompt = ExitPrompt()
            val guard = assertNotNull(scope.exitGuard)
            listOf(guard).requestExit(prompt) { error("Dirty editor must ask before closing") }
            val stale = assertNotNull(prompt.question)
            vault.lock()
            receiver.await(ReceiveStage.CLEARED)
            yield()
            assertNull(prompt.question)
            stale(true)
            assertEquals(NavigationIntent.PopById(scope.screenId, false), scope.intents.single())
            assertNotNull(state.onSave)()
            assertTrue(store.rows().isEmpty() && store.uploads.stagedContents.isEmpty())
        }
    }

    @Test
    fun oldPhoneCreatesOnlyConcealedFieldsAndSafeFilesAfterReview() = exchange(legacy = true) { receiver, wire, vault ->
        wire.complete(receiver, vault)
        withReceivedEditor(receiver, vault) { state, store, _ ->
            val row = state.items.filterIsInstance<EditorItem.CustomField>().single()
            val field = row.state.value as EditorItem.CustomField.State.Text
            assertTrue(field.hidden)
            assertEquals("secret", field.text.text)
            assertTrue(store.rows().isEmpty())
            assertNotNull(state.onSave)()
            receiver.await(ReceiveStage.CLEARED)
            val stored = store.rows().single().data_.toDomain(UploadTestPasswordStrength)
            assertEquals(DSecret.Type.SecureNote, stored.type)
            assertEquals(DSecret.Field.Type.Hidden, stored.fields.single().type)
            assertEquals("secret", stored.fields.single().value)
            assertEquals("_dir__t.txt", (stored.attachments.single() as DSecret.Attachment.Local).fileName)
        }
    }

    @Test
    fun cancelledReviewDoesNotSaveOrResumeAndRetiredControlsCannotSubmit() = exchange { receiver, wire, vault ->
        wire.complete(receiver, vault)
        vault.canWrite.value = false
        assertNull(receiver.beginReview())
        vault.canWrite.value = true
        withReceivedEditor(receiver, vault) { state, fixture, _ ->
            val submit = assertNotNull(state.onSave)
            vault.canWrite.value = false
            submit()
            yield()
            assertTrue(fixture.rows().isEmpty() && fixture.uploads.stagedContents.isEmpty())
        }
        vault.canWrite.value = true
        assertEquals(ReceiveStage.RECEIVED, receiver.state.value.stage)
        withReceivedEditor(receiver, vault) { state, fixture, _ ->
            vault.lock()
            assertNotNull(state.onSave)()
            receiver.await(ReceiveStage.CLEARED)
            assertTrue(fixture.rows().isEmpty() && fixture.uploads.stagedContents.isEmpty())
        }
        assertFalse(receiver.saved)
    }

    @Test
    fun editorIsSingleUseAndHasNoAccessAfterDismissalOrLock() = exchange { receiver, wire, vault ->
        assertNull(receiver.beginReview())
        wire.complete(receiver, vault)
        receiver.toggle(0)
        val first = assertNotNull(receiver.beginReview())
        assertTrue(first.live)
        assertNull(receiver.state.value.fields.single().revealed)
        assertNull(receiver.beginReview())
        val cancelled = first.open(0)
        first.close()
        cancelled.use { assertFails { it.readByteArray() } }
        val next = assertNotNull(receiver.beginReview())
        assertNull(first.manifest())
        assertFails { first.open(0) }
        assertEquals("secret", next.manifest()?.fields?.single()?.value)
        first.saved()
        assertFalse(receiver.saved)
        val retired = next.open(0)
        vault.lock()
        retired.use { assertFails { it.readByteArray() } }
        assertFalse(next.live)
        assertFails { next.open(0) }
        receiver.await(ReceiveStage.CLEARED)
        assertNull(next.manifest())
        assertNull(receiver.beginReview())
    }

    @Test
    fun deliveryStopsTheTimerAndAReplacementVaultRevokesTheReview() = exchange { receiver, wire, vault ->
        receiver.await(ReceiveStage.CODE)
        assertTrue(receiver.seconds.value > 0)
        wire.complete(receiver, vault)
        assertEquals(0, receiver.seconds.value)
        val review = assertNotNull(receiver.beginReview())
        val source = review.open(0)
        assertTrue(review.live)
        assertEquals(0, receiver.seconds.value)
        vault.unlock()
        val cleared = receiver.await(ReceiveStage.CLEARED)
        source.use { assertFails { it.readByteArray() } }
        assertTrue(cleared.fields.isEmpty() && cleared.files.isEmpty())
        assertNull(receiver.attachment(0))
        assertNull(review.manifest())
        assertFails { review.open(0) }
    }
}

private fun exchange(
    legacy: Boolean = false,
    heartbeatMs: Long = SHARE_HEARTBEAT_MS,
    afterReceive: suspend (CoroutineScope) -> Unit = {},
    test: suspend (ItemReceive, Wire, BrowserFixture) -> Unit,
) = browserTest { scope ->
    val vault = BrowserFixture(scope)
    val wire = Wire()
    val receiver = ItemReceive(
        scope,
        vault.shareSession(),
        {
            ItemReceivePeer(wire, vault.crypto, it, heartbeatMs).run("025816")
            afterReceive(scope)
        },
        canSave = vault.canWrite,
    ) { error("Unexpected copy") }
    withTimeout(20_000) {
        withContext(Dispatchers.Main) {
            val offer = ShareProtocol.webOffer()
            val supported = if (legacy) emptySet() else offer.capabilities.toSet()
            wire.send(ShareProtocol.negotiate(offer, ShareProfile.Web, supported))
            test(receiver, wire, vault)
            receiver.close()
        }
    }
}

private class Wire : ByteStream {
    val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    val sent = mutableListOf<ShareMessage>()
    var onPing: suspend () -> Unit = {}

    fun send(message: ShareMessage) = incoming.trySend(ShareProtocol.encode(message)).getOrThrow()

    fun packet(
        part: Int,
        bytes: ByteArray,
    ) = incoming.trySend(byteArrayOf(part.toByte(), 0, 0, 0) + bytes).getOrThrow()

    suspend fun start(receiver: ItemReceive) {
        receiver.await(ReceiveStage.CODE)
        receiver.verify("025816")
        receiver.await(ReceiveStage.CONFIRM)
        send(ShareMessage.Ready)
        send(ShareMessage.Preparing)
    }

    fun manifest(hash: String) {
        val data = WebManifest(
            listOf(WebManifest.Field("label", "secret")),
            listOf(WebManifest.FileInfo("../dir/\u202Et.txt", 1, hash)),
        ).encode()
        send(ShareMessage.TransferStart(data.size))
        packet(0, data)
    }

    suspend fun deliver(
        receiver: ItemReceive,
        manifest: WebManifest,
        files: List<ByteArray> = emptyList(),
    ) {
        start(receiver)
        val data = manifest.encode()
        send(ShareMessage.TransferStart(data.size))
        packet(0, data)
        files.forEachIndexed { index, bytes -> if (bytes.isNotEmpty()) packet(index + 1, bytes) }
        send(ShareMessage.Finish)
        receiver.await(ReceiveStage.RECEIVED)
    }

    suspend fun deliverFiles(
        receiver: ItemReceive,
        vault: BrowserFixture,
    ): List<ByteArray> {
        val files = listOf(byteArrayOf(), byteArrayOf(1, 2, 3), byteArrayOf(4))
        val manifest = WebManifest(
            emptyList(),
            files.map { WebManifest.FileInfo("a.bin", it.size, vault.crypto.hashSha256(it).toHexString()) },
        )
        deliver(receiver, manifest, files)
        return files
    }

    suspend fun complete(
        receiver: ItemReceive,
        vault: BrowserFixture,
    ) {
        start(receiver)
        manifest(vault.crypto.hashSha256(byteArrayOf(3)).toHexString())
        packet(1, byteArrayOf(3))
        send(ShareMessage.Finish)
        val state = receiver.await(ReceiveStage.RECEIVED)
        assertEquals(ShareMessage.Received, sent.last())
        assertEquals("_dir__t.txt", state.files.single().name)
    }

    override suspend fun read() = incoming.receive()

    override suspend fun write(bytes: ByteArray) {
        val message = ShareProtocol.decode(bytes)
        if (message == ShareMessage.Ping) onPing()
        sent += message
    }

    override suspend fun awaitWritable() = Unit

    override suspend fun close() = Unit
}

class ItemReceiveChannelTest {
    @Test
    fun receiptFollowsAnInFlightPingWithoutCancellingIt() = exchange(heartbeatMs = 20) { receiver, wire, _ ->
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        wire.onPing = {
            started.complete(Unit)
            release.await()
        }
        wire.start(receiver)
        val bytes = WebManifest(listOf(WebManifest.Field("Name", "Value")), emptyList()).encode()
        wire.send(ShareMessage.TransferStart(bytes.size))
        wire.packet(0, bytes)
        receiver.await(ReceiveStage.RECEIVING)
        started.await()
        wire.send(ShareMessage.Finish)
        yield()
        release.complete(Unit)
        receiver.await(ReceiveStage.RECEIVED)
        assertEquals(listOf(ShareMessage.Ping, ShareMessage.Received), wire.sent.takeLast(2))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun silentRelayTimesOutBeforeAndAfterShowingTheInvitation() = runTest {
        for (show in listOf(false, true)) {
            val relay = TestRelayWire(TestRelay())
            var waiting = false
            val start = testScheduler.currentTime
            relay.dial { wire ->
                val silent = object : RelayWire by wire {
                    override suspend fun send(frame: Frame) {
                        if (show && frame is Frame.Text && frame.readText() != RelayCodec.PING) wire.send(frame)
                    }
                }
                assertFailsWith<TimeoutCancellationException> {
                    withTimeout(60_000) { silent.joinShareRoom("a".repeat(64)) { waiting = true } }
                }
                null
            }
            assertEquals(show, waiting)
            assertEquals(if (show) SharePeer.IDLE_MS else SHARE_NEGOTIATE_MS, testScheduler.currentTime - start)
        }
    }

    @Test
    fun aLockedVaultNeverCreatesAnInvitation() = browserTest { scope ->
        val vault = BrowserFixture(scope)
        vault.lock()
        val relay = TestRelayWire(TestRelay())
        val channel = ItemReceiveChannel(relay, vault.crypto)
        val receiver = ItemReceive(scope, vault.shareSession(), channel::receive) {}
        withTimeout(5_000) { receiver.await(ReceiveStage.FAILED) }
        assertEquals(0, relay.dials.get())
    }

    @Test
    fun anotherPeerDuringSetupInvalidatesTheInvitation() = browserTest { scope ->
        val vault = BrowserFixture(scope)
        val relay = TestRelay()
        val wire = TestRelayWire(relay)
        val channel = ItemReceiveChannel(wire, vault.crypto)
        withTimeout(5_000) {
            withContext(Dispatchers.Main) {
                val receiver = ItemReceive(scope, vault.shareSession(), channel::receive) {}
                receiver.await(ReceiveStage.SCAN)
                val room = relay.room(wire.rooms.values.single().single())
                val first = room.join()
                try {
                    assertNull(receiver.await(ReceiveStage.CONNECTING).invitation)
                    val extra = room.join()
                    try {
                        assertNull(receiver.await(ReceiveStage.FAILED).invitation)
                        assertEquals(1, wire.joins.get())
                    } finally {
                        room.leave(extra)
                    }
                } finally {
                    room.leave(first)
                    receiver.close()
                }
            }
        }
    }

    @Test
    fun losingTheRelayRequiresAFreshInvitation() = browserTest { scope ->
        val vault = BrowserFixture(scope)
        val wire = TestRelayWire(TestRelay())
        val channel = ItemReceiveChannel(wire, vault.crypto)
        withTimeout(5_000) {
            withContext(Dispatchers.Main) {
                val first = ItemReceive(scope, vault.shareSession(), channel::receive) {}
                val invitation = first.await(ReceiveStage.SCAN).invitation
                wire.dropAll()
                assertNull(first.await(ReceiveStage.FAILED).invitation)
                assertEquals(1, wire.dials.get())
                val next = ItemReceive(scope, vault.shareSession(), channel::receive) {}
                assertTrue(next.await(ReceiveStage.SCAN).invitation != invitation)
                assertEquals(2, wire.rooms.values.flatten().toSet().size)
                next.close()
                assertNull(next.state.value.invitation)
            }
        }
    }
}
