package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.browser.BrowserFixture
import com.artemchep.keyguard.common.service.browser.ItemReceive
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.common.service.browser.await
import com.artemchep.keyguard.common.service.browser.beginReview
import com.artemchep.keyguard.common.service.crypto.GpgKeyEditorImportReconciler
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.DiskHandle
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Exercise the same editor, save gate, account selection and database writer as either renderer. */
internal suspend fun verifyReceivedLoginImport(
    receiver: ItemReceive,
    vault: BrowserFixture,
) {
    withReceivedEditor(receiver, vault) { state, fixture, scope ->
        assertEquals("account", state.ownership.data.accountId)
        assertEquals("alice", state.items.filterIsInstance<EditorItem.Username>().single().state.value.value.text)
        val title = state.items.filterIsInstance<EditorItem.Title>().single().state.value
        assertEquals("item_receive_default_name", title.text)
        val attachment = state.items.filterIsInstance<EditorItem.Attachment>().single().state.value
        assertEquals("file.bin", attachment.name.text)
        assertTrue(fixture.rows().isEmpty())
        assertTrue(fixture.uploads.stagedContents.isEmpty())
        assertNotNull(title.onChange)("My received login")
        assertNotNull(attachment.name.onChange)("renamed.bin")
        val save = assertNotNull(state.onSave)
        save()
        save()
        receiver.await(ReceiveStage.CLEARED)
        val stored = fixture.rows().single().data_.toDomain(UploadTestPasswordStrength)
        assertEquals("My received login", stored.name)
        assertEquals(DSecret.Type.Login, stored.type)
        assertEquals("alice", stored.login?.username)
        assertNull(stored.login?.password)
        assertTrue(stored.uris.isEmpty() && stored.fields.isEmpty())
        assertEquals("renamed.bin", (stored.attachments.single() as DSecret.Attachment.Local).fileName)
        assertTrue(fixture.uploads.stagedSources.isEmpty())
        assertContentEquals(ByteArray(72_023) { it.toByte() }, fixture.uploads.stagedContents.single())
        val result = scope.intents.single() as NavigationIntent.Composite
        assertEquals(NavigationIntent.PopById("receiver", false), result.list.first())
    }
}

internal suspend fun withReceivedEditor(
    receiver: ItemReceive,
    vault: BrowserFixture,
    test: suspend (AddState, AddCipherFixture, AddStateTestScope) -> Unit,
) {
    val review = assertNotNull(receiver.beginReview("receiver"))
    assertNull(receiver.beginReview())
    val args = AddRoute.Args(received = review)
    assertNull(args.draftTarget("account"))
    assertFalse(args.toString().contains("alice"))
    val work = CoroutineScope(Dispatchers.Main.immediate + Job())
    val base = AddStateTestScope(work)
    val scope = object : RememberStateFlowScope by base {
        override suspend fun loadDiskHandle(
            key: String,
            global: Boolean,
        ): DiskHandle = unused()

        override fun copier() = CopyText(unused(), base, {})
    }
    AddCipherFixture().use { fixture ->
        try {
            val states = MutableStateFlow<AddState?>(null)
            val flow = scope.addCipherStateProducer(args, fixture.dependencies(vault))
            work.launch { flow.collect { states.value = it.getOrNull() } }
            val ready = states.filterNotNull().first { it.onSave != null }
            assertFalse(ready.editor.dirty)
            assertNull(ready.editor.restoredDraft)
            assertNull(base.mutablePersistedFlow<String?>("title") { null }.value)
            test(ready, fixture, base)
        } finally {
            work.coroutineContext.job.cancelAndJoin()
        }
    }
}

private inline fun <reified T> unused(): T = keyguardTestProxy { name, _ ->
    error("Unexpected ${T::class.simpleName}.$name")
}

private fun AddCipherFixture.dependencies(vault: BrowserFixture): VaultEditorDependencies {
    val database = UploadTestVaultDatabaseManager(database)
    val account = DAccount(AccountId("account"), null, "test", null, null, AccountType.BITWARDEN)
    return VaultEditorDependencies(
        drafts = EditorDraftStore(database),
        getAccounts = keyguardTestProxy { _, _ -> flowOf(listOf(account)) },
        getProfiles = keyguardTestProxy { _, _ -> vault.profiles },
        getOrganizations = keyguardTestProxy { _, _ -> flowOf(emptyList<Nothing>()) },
        getCollections = keyguardTestProxy { _, _ -> vault.collections },
        getCanWrite = keyguardTestProxy { _, _ -> vault.canWrite },
        getFolders = keyguardTestProxy { _, _ -> vault.folders },
        getCiphers = keyguardTestProxy { _, _ -> vault.ciphers },
        iconVault = database,
        cipherMerge = unused(),
        getAppIcons = keyguardTestProxy { _, _ -> flowOf(false) },
        getWebsiteIcons = keyguardTestProxy { _, _ -> flowOf(false) },
        getGravatarUrl = unused(),
        getMarkdown = keyguardTestProxy { _, _ -> flowOf(false) },
        textService = unused(),
        fileService = unused(),
        dateFormatter = unused(),
        sshKeyImportService = unused(),
        sshCertificateParser = unused(),
        gpgKeyImportService = unused(),
        gpgKeyEditorImportReconciler = GpgKeyEditorImportReconciler(unused(), unused(), unused()),
        gpgPublicKeyParser = unused(),
        gpgKeyExpirationService = unused(),
        gpgUserIdReplacementService = unused(),
        gpgUserIdUpdateService = unused(),
        gpgUserIdRevocationService = unused(),
        otpMigrationService = unused(),
        getAutofillDefaultMatchDetection = keyguardTestProxy { _, _ -> flowOf(DSecret.Uri.MatchType.Domain) },
        cipherUnsecureUrlCheck = keyguardTestProxy { _, _ -> false },
        showMessage = unused(),
        addCipher = useCase,
        confirmationRouteFactory = ConfirmationRouteFactoryDefault,
    )
}
