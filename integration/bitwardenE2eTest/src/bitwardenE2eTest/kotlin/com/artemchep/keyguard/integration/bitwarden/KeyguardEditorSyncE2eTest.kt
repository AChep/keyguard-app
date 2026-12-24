package com.artemchep.keyguard.integration.bitwarden

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.home.vault.add.withSyncEditor
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock

class KeyguardEditorSyncE2eTest {
    @Test
    fun `independent edits survive a round trip to a fresh client`() = runE2eTest {
        val account = seedLogin()
        clients(account) { local, peer ->
            withSyncEditor(local.db, cryptoGenerator, base64Service, ConstantPasswordStrength) {
                form.title.onChange("Local title")
                peer.updateCipher(peer.ciphers().single().copy(notes = "Peer notes"))
                peer.sync()
                local.sync()
                notes.sink.first { it.text == "Peer notes" }
                assertEquals("Local title", form.capture().title)
                assertNull(state.value.review)
                save()
            }
            local.sync()
        }
        val saved = reopen(account).single()
        assertEquals("Local title", saved.name)
        assertEquals("Peer notes", saved.notes)
        assertLogin(saved)
    }

    @Test
    fun `sync between submit and commit blocks the stale write and allows review`() = runE2eTest {
        val account = seedLogin()
        clients(account) { local, peer ->
            withSyncEditor(local.db, cryptoGenerator, base64Service, ConstantPasswordStrength) {
                form.title.onChange("Local title")
                notes.onChange("Local notes")
                val stale = submit {
                    peer.updateCipher(peer.ciphers().single().copy(name = "Peer title"))
                    peer.sync()
                    local.sync()
                }
                state.first { it.review != null && !it.saving }
                assertFalse(stale.isCompleted)
                assertEquals("Peer title", local.ciphers().single().name)
                assertEquals("Local title", form.capture().title)
                resolveTitle(ConflictChoice.UseLatest)
                waitPastServerWrite()
                save()
            }
            local.sync()
        }
        val saved = reopen(account).single()
        assertEquals("Peer title", saved.name)
        assertEquals("Local notes", saved.notes)
        assertLogin(saved)
    }

    @Test
    fun `reopening a draft after sync requires review and preserves the new password`() = runE2eTest {
        val account = seedLogin()
        clients(account) { local, peer ->
            withSyncEditor(local.db, cryptoGenerator, base64Service, ConstantPasswordStrength) {
                form.title.onChange("Draft title")
                state.first { it.dirty }
            }
            val item = peer.ciphers().single()
            peer.updateCipher(
                item.copy(name = "Peer title", login = assertNotNull(item.login).copy(password = "updated")),
            )
            peer.sync()
            local.sync()
            withSyncEditor(local.db, cryptoGenerator, base64Service, ConstantPasswordStrength) {
                assertEquals("Draft title", form.capture().title)
                resolveTitle(ConflictChoice.KeepMine)
                assertEquals("updated", form.capture().password)
                save()
            }
            local.sync()
            withSyncEditor(local.db, cryptoGenerator, base64Service, ConstantPasswordStrength) {
                assertFalse(state.value.dirty)
                assertNull(state.value.review)
            }
        }
        val saved = reopen(account).single()
        assertEquals("Draft title", saved.name)
        assertEquals("updated", saved.login?.password)
    }

    @Test
    fun `remote trash allows an explicit new copy and leaves the original in trash`() = runE2eTest {
        val account = seedLogin()
        clients(account) { local, peer ->
            withSyncEditor(local.db, cryptoGenerator, base64Service, ConstantPasswordStrength) {
                form.title.onChange("Recovered")
                peer.insertCipher(peer.ciphers().single().copy(deletedDate = Clock.System.now()))
                peer.sync()
                local.sync()
                val deleted = state.first { it.deleted != null }
                assertFalse(deleted.canSave)
                val original = local.ciphers().single()
                assertNotNull(original.deletedDate)
                assertNotEquals(original.cipherId, save(assertNotNull(deleted.deleted)))
            }
            local.sync()
        }
        val items = reopen(account)
        val original = items.single { it.deletedDate != null }
        val copy = items.single { it.deletedDate == null }
        assertEquals("Original", original.name)
        assertEquals("Recovered", copy.name)
        assertNotEquals(assertNotNull(original.service.remote).id, assertNotNull(copy.service.remote).id)
        assertLogin(copy)
        assertLogin(original)
    }

    private suspend fun VaultwardenFixture.seedLogin(): TestAccount {
        val account = accounts.register()
        accounts.createLoginCipher(
            keyguardLogin(account).login.accessToken,
            account,
            "Original",
            "alice",
            "initial-password",
            uri = "https://example.com",
        )
        return account
    }

    private suspend fun VaultwardenFixture.clients(
        account: TestAccount,
        block: suspend (KeyguardSyncEngine, KeyguardSyncEngine) -> Unit,
    ) {
        KeyguardSyncEngine.create(this, keyguardLogin(account)).use { local ->
            KeyguardSyncEngine.create(this, keyguardLogin(account)).use { peer ->
                local.sync()
                peer.sync()
                waitPastServerWrite()
                block(local, peer)
            }
        }
    }

    private suspend fun VaultwardenFixture.reopen(account: TestAccount) =
        KeyguardSyncEngine.create(this, keyguardLogin(account)).use {
            it.sync()
            it.ciphers()
        }

    private fun assertLogin(cipher: BitwardenCipher) {
        val login = assertNotNull(cipher.login)
        assertEquals("alice", login.username)
        assertEquals("initial-password", login.password)
        assertEquals("https://example.com", login.uris.single().uri)
    }
}
