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
import com.artemchep.keyguard.provider.bitwarden.sync.v2.testCipher
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.request
import com.artemchep.keyguard.provider.keyguard.sync.assertMigratesToSchema
import com.artemchep.keyguard.provider.keyguard.sync.createWithEarlierTable
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class AddEditorDraftTest {
    private fun createVersion35(driver: JdbcSqliteDriver) {
        createWithEarlierTable(
            driver,
            "editorDraft",
            "ALTER TABLE send DROP COLUMN dataRevCounter",
            "DROP TABLE entryIcon",
        )
    }

    @Test
    fun publicReleaseUpgradeMatchesFreshInstall() {
        assertMigratesToSchema("send", 35, ::createVersion35, later = listOf(36))
        assertMigratesToSchema("editorDraft", 35, ::createVersion35, later = listOf(36, 37))
    }

    @Test
    fun migrationKeepsOldDraftsAndAllowsAnIndependentNewItem() = runTest {
        openDriver().use { driver ->
            createVersion35(driver)
            Database.Schema.migrate(driver, 35, 37)
            val db = createUploadTestDatabase(driver)
            val now = Instant.fromEpochSeconds(1)
            val cipher = testCipher("c", "remote", now, now, emptyList())
            db.insertUploadTestAccount(cipher.accountId)
            db.cipherQueries.insert(
                cipherId = cipher.cipherId,
                accountId = cipher.accountId,
                folderId = null,
                data = cipher,
                updatedAt = now,
            )
            val send = BitwardenSend(
                accountId = cipher.accountId,
                sendId = "s",
                accessId = "i",
                revisionDate = now,
                service = BitwardenService(),
                name = "title",
                notes = null,
                accessCount = 0,
            )
            db.sendQueries.insert(data = send, accountId = send.accountId, sendId = send.sendId)
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(db))
            val item = DraftTarget(cipher.accountId, "SecureNote", cipherId = cipher.cipherId)
            val message = DraftTarget(send.accountId, "Text", sendId = send.sendId)
            for (target in listOf(item, message)) {
                val old = assertNotNull(store.open(target, null))
                old.checkpoint(target.kind)
                old.release()
            }

            Database.Schema.migrate(driver, 37, 38)
            assertEquals(item.kind, store.open(item, null)?.restored)
            assertEquals(message.kind, store.open(message, null)?.restored)
            val login = DraftTarget(cipher.accountId, "Login")
            val fresh = assertNotNull(store.open(login, null))
            assertTrue(fresh.checkpoint("new", login.accountId))
            val other = assertNotNull(store.open(login, null))
            assertFalse(other.checkpoint("conflict", login.accountId))
            fresh.release()
            assertEquals("new", store.open(login, null)?.restored)
            db.accountQueries.deleteByAccountId(login.accountId)
            assertNull(store.open(login, null))
            assertNull(db.editorDraftQueries.findNewItemById(fresh.id, login.kind).executeAsOneOrNull())
        }
    }

    @Test
    fun theFirstWriterKeepsItsDraftAcrossCompetingEditsAndAccountChanges() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.database.insertUploadTestAccount("other")
            val store = EditorDraftStore(UploadTestVaultDatabaseManager(fixture.database))
            val login = DraftTarget("account", "Login")
            val first = assertNotNull(store.open(login, null))
            val second = assertNotNull(store.open(login, null))
            assertTrue(first.checkpoint("first", "account"))
            assertFalse(second.checkpoint("second", "account"))
            assertTrue(second.checkpoint("other", "other"))
            assertFalse(first.checkpoint("conflict", "other"))
            first.release()
            second.release()
            assertEquals("first", store.open(login, null)?.restored)
            assertEquals("other", store.open(login.copy(accountId = "other"), null)?.restored)
        }
    }

    @Test
    fun warmEditorFollowsItsDraftAcrossAccountChangesAndRetiresTheOldWriter() = runTest {
        AddCipherFixture().use { fixture ->
            val db = fixture.database
            db.insertUploadTestAccount("other")
            val manager = UploadTestVaultDatabaseManager(db)
            val store = EditorDraftStore(manager)
            val login = DraftTarget("account", "Login")
            val other = login.copy(accountId = "other")
            val first = assertNotNull(store.open(login, null))
            first.checkpoint("private", "other")
            val competing = assertNotNull(store.open(other, null))
            assertNull(competing.restored)
            assertFalse(competing.checkpoint("unrelated", "other"))
            val next = EditorDraftStore(manager)
            assertNull(next.open(login, null)?.restored)
            assertNull(next.open(other.copy(kind = "Card"), first.id)?.restored)
            val resumed = assertNotNull(next.open(login, first.id))
            assertEquals("private", resumed.restored)
            assertEquals(first.id, resumed.id)
            first.checkpoint("late")
            first.discard()
            resumed.release()
            assertEquals("private", next.open(other, null)?.restored)
            fixture.driver.execute(null, "UPDATE editorDraft SET updatedAt = 0", 0)
            assertNull(EditorDraftStore(manager).open(other, null)?.restored)
        }
    }

    @Test
    fun newItemSaveRollsBackTheDraftDeletionOnFailureAndConsumesItOnSuccess() = runTest {
        AddCipherFixture().use { fixture ->
            val manager = UploadTestVaultDatabaseManager(fixture.database)
            val store = EditorDraftStore(manager)
            val draft = assertNotNull(store.open(DraftTarget("account", "SecureNote"), null))
            draft.checkpoint("draft")
            val input = request().copy(draftLease = draft.token)
            fixture.driver.execute(
                null,
                "CREATE TRIGGER failSave BEFORE INSERT ON cipher BEGIN SELECT RAISE(ABORT, 'failure'); END",
                0,
            )
            assertFailsWith<SQLException> { fixture.save(mapOf(null to input)) }
            val dao = fixture.database.editorDraftQueries
            assertEquals("draft", dao.findNewItemById(draft.id, "SecureNote").executeAsOne().payload)
            fixture.driver.execute(null, "DROP TRIGGER failSave", 0)
            fixture.save(mapOf(null to input))
            draft.checkpoint("late")
            assertNull(dao.findNewItemById(draft.id, "SecureNote").executeAsOneOrNull())
            assertEquals("Report", fixture.rows().single().data_.name)
        }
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
