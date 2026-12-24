package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.local
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.request
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class DeletedItemCopyTest {
    @Test
    fun trashedOriginalIsUnchangedAndCopyGetsItsOwnIdentity() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val first = fixture.rows().single().data_
            fixture.insert(first.copy(deletedDate = first.revisionDate))
            val original = fixture.rows().single()
            val deleted = DeletedItem(original.accountId, original.cipherId, original.dataRevCounter)
            val copy = request().copy(title = "Recovered", copyOfDeleted = deleted)
            val id = fixture.save(mapOf(null to copy)).single()
            assertNotEquals(original.cipherId, id)
            assertEquals(original, fixture.rows().single { it.cipherId == original.cipherId })
            val created = fixture.rows().single { it.cipherId == id }.data_
            assertEquals("Recovered", created.name)
            assertNull(created.deletedDate)
            assertNull(created.service.remote)
        }
    }

    @Test
    fun reappearingDuringUploadAbortsCreationAndCleansUpStaging() = runTest {
        AddCipherFixture().use { fixture ->
            fixture.create(request())
            val original = fixture.rows().single()
            fixture.database.cipherQueries.deleteByCipherId(original.cipherId)
            val absent = DeletedItem(original.accountId, original.cipherId, null)
            val copy = request(local("file")).copy(copyOfDeleted = absent)
            fixture.uploads.beforeStage = { fixture.insert(original.data_) }
            assertFailsWith<StaleEditException> { fixture.save(mapOf(null to copy)) }
            assertEquals(original.cipherId, fixture.rows().single().cipherId)
            assertEquals(1, fixture.uploads.stagedPaths.size)
            assertEquals(fixture.uploads.stagedPaths, fixture.uploads.deletedPaths)
        }
    }

    @Test
    fun deletedSendRequiresTheSameAccountAndAnUnchangedDeletion() = runTest {
        AddCipherFixture().use { fixture ->
            val now = Instant.fromEpochSeconds(1)
            val original = DeletedItem("account", "send", null)
            val copy = CreateSendRequest(
                now = now,
                ownership = CreateSendRequest.Ownership("account"),
                type = DSend.Type.Text,
                title = "New Send",
                text = CreateSendRequest.Text("edited", false),
                copyOfDeleted = original,
            )
            val db = fixture.database
            val createdId = fixture.createSend(copy)
            assertNotEquals(original.id, createdId)
            val created = db.sendQueries.getBySendId(createdId).executeAsOne().data_
            assertEquals("", created.accessId)
            assertNull(created.service.remote)
            assertEquals("edited", created.text?.text)
            assertFailsWith<StaleEditException> {
                fixture.createSend(copy.copy(ownership = CreateSendRequest.Ownership("different")))
            }
            val restored = BitwardenSend(
                accountId = original.accountId,
                sendId = original.id,
                accessId = "access",
                revisionDate = now,
                service = BitwardenService(),
                name = "title",
                notes = null,
                accessCount = 0,
            )
            db.sendQueries.insert(data = restored, accountId = original.accountId, sendId = original.id)
            assertFailsWith<StaleEditException> { fixture.createSend(copy) }
            assertFailsWith<StaleEditException> {
                fixture.createSend(copy.copy(copyOfDeleted = original.copy(revision = 0)))
            }
        }
    }
}
