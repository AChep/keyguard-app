package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.CreateRequest.Merge.PostAction
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.bitwarden.strategy.CipherSyncStrategy
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.ServerItemMeta
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncAction
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncDiffer
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.local
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.request
import kotlinx.coroutines.test.runTest
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class AddCipherVersionTest {
    @Test
    fun `versioned edit never recreates a missing cipher`() = runTest {
        AddCipherFixture().use { fixture ->
            val edit = request().copy(expectedVersion = CipherVersion("account", "gone", 0L))
            assertFailsWith<StaleEditException> { fixture.save(mapOf("gone" to edit)) }
            assertTrue(fixture.rows().isEmpty())
        }
    }

    @Test
    fun `a concurrent write during upload staging wins and the failed edit releases its file`() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val row = fixture.rows().single()
            val edit = request(local("file")).copy(
                title = "Draft",
                expectedVersion = CipherVersion(row.accountId, row.cipherId, row.dataRevCounter),
            )
            fixture.uploads.beforeStage = { fixture.insert(row.data_.copy(name = "Newer")) }
            assertFailsWith<StaleEditException> { fixture.save(mapOf(row.cipherId to edit)) }
            assertEquals("Newer", fixture.rows().single().data_.name)
            assertTrue(fixture.uploads.stagedPaths.isNotEmpty())
            assertEquals(fixture.uploads.stagedPaths, fixture.uploads.deletedPaths)
            assertTrue(fixture.uploads.existingPaths.isEmpty())
        }
    }

    @Test
    fun `a version authorizes one write and cannot be reused`() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val row = fixture.rows().single()
            val edit = request().copy(
                title = "Saved",
                expectedVersion = CipherVersion(row.accountId, row.cipherId, row.dataRevCounter),
            )
            fixture.save(mapOf(row.cipherId to edit))
            assertFailsWith<StaleEditException> { fixture.save(mapOf(row.cipherId to edit)) }
            assertEquals("Saved", fixture.rows().single().data_.name)
        }
    }

    @Test
    fun collectionBecomingReadOnlyDuringStagingPreventsCommit() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val cipher = fixture.rows().single().data_.copy(collectionIds = setOf("shared"))
            fixture.insert(cipher)
            val row = fixture.rows().single()
            val collection = BitwardenCollection(
                accountId = row.accountId, collectionId = "shared", externalId = null, organizationId = null,
                revisionDate = cipher.revisionDate, name = "Shared", service = BitwardenService(),
                hidePasswords = false, readOnly = false,
            )
            val dao = fixture.database.collectionQueries
            dao.insert(data = collection, accountId = row.accountId, collectionId = "shared")
            fixture.uploads.beforeStage = {
                dao.insert(data = collection.copy(readOnly = true), accountId = row.accountId, collectionId = "shared")
            }
            val edit = request(local("file")).copy(
                expectedVersion = CipherVersion(row.accountId, row.cipherId, row.dataRevCounter),
            )
            assertFailsWith<StaleEditException> { fixture.save(mapOf(row.cipherId to edit)) }
            assertTrue(fixture.uploads.stagedPaths.isNotEmpty())
            assertEquals(row, fixture.rows().single())
        }
    }

    private suspend fun AddCipherFixture.prepareMerge(action: PostAction?): CreateRequest.Merge {
        create(request().copy(title = "First"), request().copy(title = "Second"))
        val sources = rows().map { row ->
            EditSource(
                row.data_.toDomain(UploadTestPasswordStrength),
                CipherVersion(row.accountId, row.cipherId, row.dataRevCounter),
            )
        }
        return CreateRequest.Merge(sources, action)
    }

    @Test
    fun `a concurrent change to either original cancels the entire merge and releases the upload`() = runTest {
        for (action in listOf(null, PostAction.ARCHIVE, PostAction.TRASH)) {
            AddCipherFixture().use { fixture ->
                val merge = fixture.prepareMerge(action)
                val previous = fixture.rows()
                val changed = previous.last().data_.copy(name = "Synced")
                fixture.uploads.beforeStage = { fixture.insert(changed) }
                assertFailsWith<StaleEditException> {
                    fixture.save(mapOf(null to request(local("file")).copy(merge = merge)))
                }
                val stored = fixture.rows().associateBy { it.cipherId }
                assertEquals(2, stored.size)
                assertEquals(previous.first(), stored.getValue(previous.first().cipherId))
                assertEquals(changed, stored.getValue(changed.cipherId).data_)
                assertTrue(fixture.uploads.stagedPaths.isNotEmpty())
                assertEquals(fixture.uploads.stagedPaths, fixture.uploads.deletedPaths)
            }
        }
    }

    @Test
    fun `merge commits one result and applies the requested action to both original versions`() = runTest {
        for (action in listOf(null, PostAction.ARCHIVE, PostAction.TRASH)) {
            AddCipherFixture().use { fixture ->
                val merge = fixture.prepareMerge(action)
                val before = fixture.rows().associateBy { it.cipherId }
                val created = fixture.save(mapOf(null to request().copy(merge = merge))).single()
                val rows = fixture.rows().associateBy { it.cipherId }
                assertEquals(3, rows.size)
                assertEquals("Report", rows.getValue(created).data_.name)
                before.forEach { (id, previous) ->
                    val updated = rows.getValue(id)
                    assertEquals(action == PostAction.TRASH, updated.data_.deletedDate != null)
                    assertEquals(action == PostAction.ARCHIVE, updated.data_.archivedDate != null)
                    if (action == null) assertEquals(previous, updated)
                    if (action == PostAction.TRASH) {
                        assertEquals(previous.data_.revisionDate, updated.data_.revisionDate)
                    }
                }
            }
        }
    }

    @Test
    fun mergeActionsUploadEvenIfTheDeviceClockLagsOrMatchesTheLastPull() = runTest {
        val time = Instant.fromEpochSeconds(1000)
        for (action in listOf(PostAction.ARCHIVE, PostAction.TRASH)) {
            for (offset in listOf(-2000, 1)) {
                AddCipherFixture().use { fixture ->
                    fixture.create(request(), request())
                    val sources = fixture.syncedSources(time)
                    val merge = CreateRequest.Merge(sources, action)
                    fixture.database.cipherQueries.transaction {
                        fixture.database.applyMergeActions(listOf(merge), emptySet(), time + offset.milliseconds)
                    }
                    for (row in fixture.rows()) {
                        val local = CipherSyncStrategy { null }.toLocalItemMeta(row.data_)
                        val remote = ServerItemMeta(requireNotNull(local.remoteId), time)
                        val diff = SyncDiffer.diff(listOf(local), listOf(remote))
                        assertIs<SyncAction.PushToServer>(diff.single())
                        if (action == PostAction.TRASH) assertEquals(time, row.data_.revisionDate)
                    }
                }
            }
        }
    }

    private suspend fun AddCipherFixture.syncedSources(time: Instant): List<EditSource<DSecret, CipherVersion>> {
        for (row in rows()) {
            val service = BitwardenService(
                remote = BitwardenService.Remote("remote-" + row.cipherId, time, null),
                version = BitwardenService.VERSION,
            )
            val saved = row.data_.copy(service = service, revisionDate = time)
            insert(saved.copy(remoteEntity = saved))
        }
        return rows().map { row ->
            EditSource(
                row.data_.toDomain(UploadTestPasswordStrength),
                CipherVersion(row.accountId, row.cipherId, row.dataRevCounter),
            )
        }
    }

    @Test
    fun `failed creation rolls back changes to all originals`() = runTest {
        AddCipherFixture().use { fixture ->
            val merge = fixture.prepareMerge(PostAction.TRASH)
            val originalRows = fixture.rows()
            fixture.driver.execute(
                identifier = null,
                sql = """
                    CREATE TRIGGER reject_merge BEFORE INSERT ON cipher
                    WHEN NOT EXISTS (SELECT 1 FROM cipher WHERE cipherId = NEW.cipherId)
                    BEGIN
                        SELECT RAISE(ABORT, 'forced merge failure');
                    END;
                """.trimIndent(),
                parameters = 0,
            )
            assertFailsWith<SQLException> { fixture.save(mapOf(null to request().copy(merge = merge))) }
            assertEquals(originalRows, fixture.rows())
        }
    }

    @Test
    fun `merge refuses a mismatched account and checks for missing originals before staging`() = runTest {
        AddCipherFixture().use { fixture ->
            val merge = fixture.prepareMerge(PostAction.ARCHIVE)
            val one = merge.sources.first()
            val other = EditSource(one.value, one.version.copy(accountId = "other"))
            val wrong = merge.copy(sources = listOf(other, merge.sources.last()))
            assertFailsWith<StaleEditException> { fixture.save(mapOf(null to request().copy(merge = wrong))) }
            fixture.driver.execute(null, "DELETE FROM cipher WHERE dataRevCounter = 0", 0)
            assertFailsWith<StaleEditException> {
                fixture.save(mapOf(null to request(local("file")).copy(merge = merge)))
            }
            assertTrue(fixture.uploads.stagedPaths.isEmpty())
            assertTrue(fixture.rows().isEmpty())
        }
    }
}
