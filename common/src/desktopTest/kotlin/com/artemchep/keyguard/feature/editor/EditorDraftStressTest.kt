package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EditorDraftStressTest {
    @Test
    fun slowStorageConflatesEditsAndRestoresTheLastOne() = exerciseWriter(closeDuringWrite = false)

    @Test
    fun closingDuringASlowWriteFlushesTheLatestEdit() = exerciseWriter(closeDuringWrite = true)

    @Test
    fun clearingDuringASlowWriteInvalidatesQueuedWritesAndTheFinalFlush() =
        exerciseWriter(closeDuringWrite = false, clear = true)

    private fun exerciseWriter(
        closeDuringWrite: Boolean,
        clear: Boolean = false,
    ) = editorWorkload {
        AddCipherFixture().use { fixture ->
            fixture.create(AddCipherFixture.request())
            val row = fixture.rows().single()
            val target = DraftTarget(row.accountId, "note", cipherId = row.cipherId)
            val database = UploadTestVaultDatabaseManager(fixture.database)
            val resume = CompletableDeferred<Unit>()
            var attempts = 0
            val manager = object : VaultDatabaseManager by database {
                override fun <T> mutate(
                    tag: String,
                    block: suspend (Database) -> T,
                ): IO<T> = database.mutate(tag) { db ->
                    if (tag == "SaveEditorDraft") {
                        attempts++
                        if (attempts == 1) resume.await()
                    }
                    block(db)
                }
            }
            val store = EditorDraftStore(manager)
            val screen = editorScreen()
            val draft = assertNotNull(screen.openEditorDraft(store, target))
            fun data(i: Int) = DraftPayload(
                row.dataRevCounter,
                setOf("title"),
                emptySet(),
                mapOf("title" to "edit $i"),
            )
            draft.checkpoint(data(0))
            runCurrent()
            assertEquals(1, attempts)
            for (i in 1..5_000) {
                draft.checkpoint(data(i))
                runCurrent()
            }
            assertEquals(1, attempts)
            if (clear) {
                val result = async { draft.clear() }
                runCurrent()
                resume.complete(Unit)
                assertTrue(result.await())
                closeEditor(screen)
                assertNull(store.open(target, null)?.restored)
                return@editorWorkload
            }
            if (!closeDuringWrite) {
                resume.complete(Unit)
                runCurrent()
            }
            closeEditor(screen)
            assertEquals(2, attempts)
            val reopened = assertNotNull(store.open(target, null))
            val restored = Json.decodeFromString<DraftPayload>(assertNotNull(reopened.restored))
            assertEquals(data(5_000), restored)
        }
    }
}
