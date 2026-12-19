package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.models.Entry
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.prepareKeePassDatabase
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.feature.home.vault.add.SyncEditor
import com.artemchep.keyguard.feature.home.vault.add.withSyncEditor
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddKeePassAccountParams
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class KeePassEditorSyncTest {
    @Test
    fun `disjoint edits persist in the same kdbx entry`() = runTest {
        val entry = editWithPeer { sync ->
            form.title.onChange("Local title")
            sync { it.copy(notes = "Peer notes") }
            notes.sink.first { it.text == "Peer notes" }
            assertEquals("Local title", form.capture().title)
            assertNull(state.value.review)
            save()
        }
        assertEquals("Local title", entry.fields[BasicField.Title()]?.content)
        assertEquals("Peer notes", entry.fields[BasicField.Notes()]?.content)
    }

    @Test
    fun `keeping a conflicting local title retains independent peer notes`() = runTest {
        val entry = editWithPeer { sync ->
            form.title.onChange("Local title")
            sync { it.copy(name = "Peer title", notes = "Peer notes") }
            resolveTitle(ConflictChoice.KeepMine)
            assertEquals("Local title", form.capture().title)
            save()
        }
        assertEquals("Local title", entry.fields[BasicField.Title()]?.content)
        assertEquals("Peer notes", entry.fields[BasicField.Notes()]?.content)
    }

    @Test
    fun `deleting an entry elsewhere requires explicit recovery under a new uuid`() = runTest {
        val entry = editWithPeer { sync ->
            form.title.onChange("Recovered")
            sync { it.copy(service = it.service.copy(deleted = true)) }
            val deleted = state.first { it.deleted != null }
            assertFalse(deleted.canSave)
            save(assertNotNull(deleted.deleted))
        }
        assertNotEquals(ORIGINAL_ID, entry.uuid.toString())
        assertEquals("Recovered", entry.fields[BasicField.Title()]?.content)
    }

    private suspend fun editWithPeer(
        edit: suspend SyncEditor.(suspend ((BitwardenCipher) -> BitwardenCipher) -> Unit) -> Unit,
    ): Entry = withTempDirectory("keepass-editor") { dir ->
        val file = dir.toFile().resolve("vault.kdbx")
        val uri = file.toURI().toString()
        val files = FileServiceImpl()
        prepareKeePassDatabase(
            fileService = files,
            params = AddKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                dbUri = uri,
                dbFileName = file.name,
                keyUri = null,
                password = "password",
            ),
        )
        val db = createTestDatabase()
        val token = insertAccount(db, uri = uri)
        val local = createOfflineCoordinator(db, files)
        insertLocalCipher(db, testBitwardenCipher(ORIGINAL_ID, "Original"))
        local.sync(token)

        val other = createTestDatabase()
        val second = insertAccount(other, uri = uri)
        val peer = createOfflineCoordinator(other, files)
        peer.sync(second)
        withSyncEditor(
            TestVaultDatabaseManager(db),
            CryptoGeneratorJvm(),
            testBase64Service,
            UploadTestPasswordStrength,
        ) {
            edit { change ->
                val item = other.cipherQueries.getByAccountId(second.id).executeAsOne().data_
                insertLocalCipher(other, change(item).copy(revisionDate = item.revisionDate + 2.seconds))
                peer.sync(second)
                local.sync(token)
            }
        }
        local.sync(token)
        openKeePassDatabase(token, files, testBase64Service).content.group.entries.single()
    }

    private companion object {
        const val ORIGINAL_ID = "11111111-1111-1111-1111-111111111111"
    }
}
