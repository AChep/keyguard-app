package com.artemchep.keyguard.feature.editor.benchmark

import app.cash.sqldelight.Query
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.DraftPayload
import com.artemchep.keyguard.feature.editor.closeEditor
import com.artemchep.keyguard.feature.editor.editorItem
import com.artemchep.keyguard.feature.editor.editorScreen
import com.artemchep.keyguard.feature.editor.editorWorkload
import com.artemchep.keyguard.feature.editor.openEditorDraft
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.VaultScalars
import com.artemchep.keyguard.feature.home.vault.add.openVaultList
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertLocalCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DraftBenchmarkTest {
    private val metrics = EditorMeasurements()
    private val item = editorItem(0)
    private val target = DraftTarget(item.accountId, "SecureNote::false", cipherId = item.id)
    private val key = VaultScalars.notes.id

    @Test
    fun persistence() = editorWorkload {
        withTempDirectory("editor-benchmark") { dir ->
            JdbcSqliteDriver("jdbc:sqlite:${dir.resolve("draft.sqlite")}").use { driver ->
                Database.Schema.create(driver)
                val db = createUploadTestDatabase(driver)
                db.insertUploadTestAccount(item.accountId)
                insertLocalCipher(db, testBitwardenCipher(item.id, accountId = item.accountId))
                val store = EditorDraftStore(UploadTestVaultDatabaseManager(db))
                for (size in listOf(1024, 64 * 1024, 256 * 1024)) {
                    roundTrip(store, size)
                }
                for (fields in listOf(0, 25, 250)) {
                    editAndPersist(store, fields)
                }
                writeFrequency(driver, store)
            }
        }
    }

    private suspend fun TestScope.roundTrip(
        store: EditorDraftStore,
        size: Int,
    ) {
        val text = "x".repeat(size)
        val data = DraftPayload(1L, setOf(key), emptySet(), mapOf(key to text))
        val lease = checkNotNull(store.open(target, null))
        var payload = ""
        metrics.measure("draft-encode", size) { payload = Json.encodeToString(data) }
        val alternate = Json.encodeToString(data.copy(values = mapOf(key to "z".repeat(size))))
        metrics.measure("draft-sqlite-write", size) {
            lease.checkpoint(if (it % 2 == 0) payload else alternate)
        }
        lease.checkpoint(payload)
        lease.release()
        lateinit var screen: AddStateTestScope
        metrics.measure(
            "draft-reopen",
            size,
            before = { screen = editorScreen() },
            after = { closeEditor(screen) },
        ) {
            val restored = checkNotNull(screen.openEditorDraft(store, target))
            val fixture = openVaultList(item, screen, restored)
            check(fixture.status.dirty && fixture.form.capture().notes == text)
        }
        checkNotNull(store.open(target, null)).discard()
    }

    private suspend fun TestScope.editAndPersist(
        store: EditorDraftStore,
        fields: Int,
    ) {
        val screen = editorScreen()
        val draft = checkNotNull(screen.openEditorDraft(store, target))
        val fixture = openVaultList(editorItem(fields), screen, draft)
        var last = ""
        metrics.measure("vault-edit-and-persist", fields) {
            last = "Title $it"
            fixture.form.title.onChange(last)
            runCurrent()
        }
        closeEditor(screen)
        val lease = checkNotNull(store.open(target, null))
        val saved = Json.decodeFromString<DraftPayload>(checkNotNull(lease.restored))
        check(saved.values[VaultScalars.title.id] == last)
        lease.discard()
    }

    private suspend fun TestScope.writeFrequency(
        driver: JdbcSqliteDriver,
        store: EditorDraftStore,
    ) {
        val screen = editorScreen()
        val draft = checkNotNull(screen.openEditorDraft(store, target))
        openVaultList(item, screen, draft)
        val notes = screen.textFieldHandle(key)
        var writes = 0
        driver.addListener("editorDraft", listener = Query.Listener { writes++ })
        repeat(100) {
            notes.onChange("edit $it")
            runCurrent()
        }
        val individual = writes
        repeat(100) { notes.onChange("burst $it") }
        runCurrent()
        println("Draft writes per 100 edits, individually=$individual, burst=${writes - individual}")
        check(individual > 0 && writes - individual == 1)
        closeEditor(screen)
        val recovered = checkNotNull(store.open(target, null))
        val saved = Json.decodeFromString<DraftPayload>(checkNotNull(recovered.restored))
        check(saved.values[key] == "burst 99")
    }
}
