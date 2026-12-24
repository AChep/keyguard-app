package com.artemchep.keyguard.integration.bitwarden

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSendRepositoryImpl
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.editorDatabase
import com.artemchep.keyguard.feature.home.vault.add.withEditorWindow
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.add.SendForm
import com.artemchep.keyguard.feature.send.add.SendOwnershipData
import com.artemchep.keyguard.feature.send.add.openSendDraft
import com.artemchep.keyguard.provider.bitwarden.upload.FailingEncryptedFilePendingUploadService
import com.artemchep.keyguard.provider.bitwarden.upload.impl.PendingUploadCoordinatorImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.AddSendImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.GetSendsImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock

class SendEditorSyncE2eTest {
    @Test
    fun `rapid save keeps peer notes and the original password protected recipient link`() = runE2eTest {
        val account = accounts.register()
        val send =
            createTextSend(account, keyguardLogin(account).login.accessToken, "Initial", password = "open sesame")
        KeyguardSyncEngine.create(this, keyguardLogin(account)).use { local ->
            KeyguardSyncEngine.create(this, keyguardLogin(account)).use { peer ->
                local.sync()
                peer.sync()
                waitPastServerWrite()
                editTextSend(local) {
                    val repository = peer.sendRepository()
                    val current = repository.get().first().single()
                    repository.put(current.copy(notes = "Peer notes", revisionDate = Clock.System.now())).bind()
                    peer.sync()
                    local.sync()
                }
                local.sync()
            }
        }
        KeyguardSyncEngine.create(this, keyguardLogin(account)).use { fresh ->
            fresh.sync()
            val saved = fresh.sendRepository().get().first().single()
            assertEquals(send.id, saved.service.remote?.id)
            assertEquals(send.accessId, saved.accessId)
            assertEquals("Peer notes", saved.notes)
            assertEquals("Edited", saved.text?.text)
            assertNotNull(saved.password)
        }
        val access = sends.accessToken(send.accessId, send.passwordHashB64)
        val encrypted = sends.access(access).getValue("text").jsonObject.string("text")
        assertEquals("Edited", accounts.decrypt(send.key, encrypted).decodeToString())
    }

    private fun KeyguardSyncEngine.sendRepository() = BitwardenSendRepositoryImpl(db, Dispatchers.Default)

    private suspend fun VaultwardenFixture.editTextSend(
        local: KeyguardSyncEngine,
        sync: suspend () -> Unit,
    ) = withEditorWindow { window ->
        val db = local.db
        val getSends = GetSendsImpl(NoopLogRepository, local.sendRepository(), window)
        val item = getSends().first().single()
        val screen = AddStateTestScope(window)
        val args = SendAddRoute.Args(item.type, initialValue = item)
        val draft = assertNotNull(screen.openSendDraft(args, EditorDraftStore(db)))
        val form = SendForm(screen, args, MutableStateFlow(SendOwnershipData(item.accountId)), draft)
        val editor = form.editor(getSends)
        editor.state.first { it.canSave }
        form.text.onChange("Edited")
        sync()
        form.note.sink.first { it.text == "Peer notes" }
        assertNull(editor.state.value.review)
        val writer = AddSendImpl(
            editorDatabase(db),
            cryptoGenerator,
            base64Service,
            PendingUploadCoordinatorImpl(FailingEncryptedFilePendingUploadService),
        )
        val saved = CompletableDeferred<Unit>()
        editor.submit(
            lease = { {} },
            capture = { Unit },
            write = { input, version, _ ->
                val request = input.request(item.type, version).copy(draftLease = draft.lease.token)
                writer(mapOf(item.id to request)).bind()
            },
            onSaved = { _, _ -> saved.complete(Unit) },
        )
        saved.await()
    }
}
