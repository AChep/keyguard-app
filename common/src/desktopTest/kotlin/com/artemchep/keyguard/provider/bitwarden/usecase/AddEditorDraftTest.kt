package com.artemchep.keyguard.provider.bitwarden.usecase

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.SendVersion
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.editor.DraftPayload
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.request
import com.artemchep.keyguard.provider.keyguard.sync.assertMigratesToSchema
import com.artemchep.keyguard.provider.keyguard.sync.createWithEarlierTable
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class AddEditorDraftTest {
    private fun createVersion36(driver: JdbcSqliteDriver) {
        createWithEarlierTable(driver, "editorDraft", "ALTER TABLE send DROP COLUMN dataRevCounter")
    }

    @Test
    fun migrationMatchesFreshInstall() {
        assertMigratesToSchema("send", 36, ::createVersion36)
        assertMigratesToSchema("editorDraft", 36, ::createVersion36)
    }

    @Test
    fun reopenAfterProcessDeathAndExpireInactiveDrafts() = runTest {
        val path = Files.createTempFile("keyguard-draft", ".sqlite")
        val url = "jdbc:sqlite:$path"
        val target = DraftTarget("account", "Text", sendId = "s")
        try {
            JdbcSqliteDriver(url).use { driver ->
                Database.Schema.create(driver)
                val db = createUploadTestDatabase(driver)
                db.insertUploadTestAccount("account")
                val row = BitwardenSend(
                    accountId = "account",
                    sendId = "s",
                    accessId = "i",
                    revisionDate = Instant.fromEpochSeconds(1),
                    service = BitwardenService(),
                    name = "title",
                    notes = null,
                    accessCount = 0,
                )
                db.sendQueries.insert(data = row, accountId = row.accountId, sendId = row.sendId)
                val store = EditorDraftStore(UploadTestVaultDatabaseManager(db))
                assertNotNull(store.open(target, null)).checkpoint("unfinished")
                // No release or navigation callbacks when the process dies.
            }
            JdbcSqliteDriver(url).use { driver ->
                val db = createUploadTestDatabase(driver)
                val manager = UploadTestVaultDatabaseManager(db)
                val active = EditorDraftStore(manager)
                active.prune().bind()
                val restored = assertNotNull(active.open(target, null))
                assertEquals("unfinished", restored.restored)
                fun stored() = db.editorDraftQueries
                    .findDraft(target.accountId, target.kind, null, target.sendId, restored.id, null)
                    .executeAsOneOrNull()

                driver.execute(null, "UPDATE editorDraft SET updatedAt = 0", 0)
                active.prune().bind()
                assertEquals("unfinished", stored()?.payload)
                // The next unlock retires stale drafts without opening another editor.
                EditorDraftStore(manager).prune().bind()
                restored.checkpoint("late")
                assertNull(stored())
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    @Test
    fun sessionsAreIsolatedAndClosedOwnersCannotRestoreDeletedRows() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request(), request())
            val manager = UploadTestVaultDatabaseManager(fixture.database)
            val store = EditorDraftStore(manager)
            val ids = fixture.rows().map { it.cipherId }
            val target = DraftTarget("account", "note", cipherId = ids[0])
            val first = assertNotNull(store.open(target, null))
            first.checkpoint("window one")
            val other = assertNotNull(store.open(target, null))
            assertNull(other.restored)
            assertNotEquals(first.id, other.id)
            val next = EditorDraftStore(manager)
            assertNull(next.open(target.copy(accountId = "elsewhere"), null))
            assertNull(next.open(target.copy(cipherId = ids[1]), null)?.restored)
            assertNull(next.open(target.copy(kind = "login"), null)?.restored)
            val reclaimed = assertNotNull(next.open(target, first.id))
            assertEquals("window one", reclaimed.restored)
            first.checkpoint("obsolete")
            reclaimed.discard()
            reclaimed.checkpoint("late")
            assertNull(EditorDraftStore(manager).open(target, null)?.restored)
        }
    }

    @Test
    fun aFailedSaveKeepsTheDraftAndACommitConsumesItAtomically() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val row = fixture.rows().single()
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
            val target = DraftTarget(row.accountId, "note", cipherId = row.cipherId)
            val lease = assertNotNull(store.open(target, null))
            val data = DraftPayload(row.dataRevCounter, setOf("title"), emptySet(), mapOf("title" to "local"))
            lease.checkpoint(Json.encodeToString(data))
            val version = CipherVersion(row.accountId, row.cipherId, row.dataRevCounter)
            val stale = request().copy(expectedVersion = version.copy(counter = -1), draftLease = lease.token)
            assertFailsWith<StaleEditException> { fixture.save(mapOf(row.cipherId to stale)) }
            val restored = assertNotNull(store.open(target, lease.id))
            assertEquals(data, Json.decodeFromString<DraftPayload>(assertNotNull(restored.restored)))
            val valid = request().copy(title = "local", expectedVersion = version, draftLease = restored.token)
            fixture.save(mapOf(row.cipherId to valid))
            restored.checkpoint("late")
            assertEquals("local", fixture.rows().single().data_.name)
            assertNull(store.open(target, restored.id)?.restored)
        }
    }

    @Test
    fun sendRevisionSeesCredentialOnlyChangesAndDeletionRemovesTheDraft() = runTest {
        openDriver().use { driver ->
            Database.Schema.create(driver)
            val db = createUploadTestDatabase(driver)
            db.insertUploadTestAccount("account")
            val manager = UploadTestVaultDatabaseManager(db)
            val send = BitwardenSend(
                accountId = "account", sendId = "send", accessId = "i", revisionDate = Instant.fromEpochSeconds(1),
                service = BitwardenService(), name = "title", notes = null, accessCount = 0, password = "previous",
            )
            db.sendQueries.insert(data = send, accountId = send.accountId, sendId = send.sendId)
            val target = DraftTarget(send.accountId, "Text", sendId = send.sendId)
            val lease = assertNotNull(EditorDraftStore(manager).open(target, null))
            val data = DraftPayload(0, setOf("options.access"), emptySet(), mapOf("options.access" to "draft"))
            lease.checkpoint(Json.encodeToString(data))
            db.sendQueries.insert(
                data = send.copy(password = "changed"),
                accountId = send.accountId,
                sendId = send.sendId,
            )
            val row = db.sendQueries.getBySendId(send.sendId).executeAsOne()
            assertEquals(1L, row.dataRevCounter)
            val current = SendVersion(row.data_, row.dataRevCounter)
            assertEquals(setOf("options.access"), data.verify(current.counter).unverified)
            db.sendQueries.deleteBySendId(send.sendId)
            db.sendQueries.insert(data = send, accountId = send.accountId, sendId = send.sendId)
            assertNull(EditorDraftStore(manager).open(target, null)?.restored)
        }
    }
}
