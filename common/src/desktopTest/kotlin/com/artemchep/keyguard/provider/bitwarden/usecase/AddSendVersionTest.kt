package com.artemchep.keyguard.provider.bitwarden.usecase

import arrow.core.some
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.PatchSendRequest
import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.SendVersion
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOptionalStringNullable
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class AddSendVersionTest {
    private val request = CreateSendRequest(
        ownership = CreateSendRequest.Ownership("account"),
        type = DSend.Type.Text,
        title = "Original",
        text = CreateSendRequest.Text("body", false),
        now = Instant.fromEpochSeconds(1_000),
    )

    @Test
    fun quickActionsPreservePendingPasswordChangesAndExplicitRemovals() = runTest {
        AddCipherFixture().use { fixture ->
            val id = fixture.createSend(request.copy(password = "new", authType = DSend.AuthType.Password))
            fun pending() = fixture.database.sendQueries.getBySendId(id).executeAsOne().data_.changes?.passwordBase64
            val password = assertIs<BitwardenOptionalStringNullable.Some>(pending())
            fixture.patchSend(id, PatchSendRequest.Data(name = "renamed".some()))
            assertEquals(password, pending())
            fixture.patchSend(id, PatchSendRequest.Data(password = null.some()))
            fixture.patchSend(id, PatchSendRequest.Data(disabled = true.some()))
            assertEquals(BitwardenOptionalStringNullable.Some(null), pending())
        }
    }

    @Test
    fun unreadableTombstoneCannotAuthorizeACopy() = runTest {
        AddCipherFixture().use { fixture ->
            val dao = fixture.database.sendQueries
            val id = fixture.createSend(request)
            val send = dao.getBySendId(id).executeAsOne().data_
            val error = BitwardenService.Error(BitwardenService.Error.CODE_DECODING_FAILED, revisionDate = request.now)
            val deleted = send.copy(service = send.service.copy(error = error, deleted = true))
            dao.insert(data = deleted, sendId = id, accountId = send.accountId)
            val version = DeletedItem(send.accountId, id, dao.getBySendId(id).executeAsOne().dataRevCounter)
            assertFailsWith<StaleEditException> { fixture.createSend(request.copy(copyOfDeleted = version)) }
            assertEquals(deleted, dao.get().executeAsOne().data_)
        }
    }

    @Test
    fun aVersionAuthorizesOneWriteAndCannotRecreateAMissingSend() = runTest {
        AddCipherFixture().use { fixture ->
            val dao = fixture.database.sendQueries
            val id = fixture.createSend(request)
            val row = dao.getBySendId(id).executeAsOne()
            val edit = request.copy(title = "Saved", expectedVersion = SendVersion(row.data_, row.dataRevCounter))
            assertEquals(id, fixture.saveSend(id, edit))
            assertFailsWith<StaleEditException> { fixture.saveSend(id, edit) }
            val saved = dao.getBySendId(id).executeAsOne()
            assertEquals("Saved", saved.data_.name)
            assertEquals(row.dataRevCounter + 1, saved.dataRevCounter)

            dao.deleteBySendId(id)
            assertFailsWith<StaleEditException> { fixture.saveSend(id, edit) }
            assertNull(dao.getBySendId(id).executeAsOneOrNull())
        }
    }

    @Test
    fun identicalRewriteDuringStagingRejectsTheEditAndReleasesTheUpload() = runTest {
        AddCipherFixture().use { fixture ->
            val dao = fixture.database.sendQueries
            val file = BitwardenSend(
                accountId = "account",
                sendId = "send",
                accessId = "access",
                revisionDate = request.now,
                service = BitwardenService(),
                name = "Original",
                notes = null,
                accessCount = 0,
                type = BitwardenSend.Type.File,
                file = BitwardenSend.File("file", "report.pdf"),
            )
            fun rewrite() = dao.insert(data = file, accountId = file.accountId, sendId = file.sendId)
            rewrite()
            val original = dao.getBySendId(file.sendId).executeAsOne()
            val edit = request.copy(
                type = DSend.Type.File,
                title = "Draft",
                file = CreateSendRequest.File("file:///report.pdf", "report.pdf"),
                expectedVersion = SendVersion(original.data_, original.dataRevCounter),
            )
            fixture.uploads.beforeStage = { rewrite() }
            assertFailsWith<StaleEditException> { fixture.saveSend(file.sendId, edit) }
            val current = dao.getBySendId(file.sendId).executeAsOne()
            assertEquals(original.data_, current.data_)
            assertEquals(original.dataRevCounter + 1, current.dataRevCounter)
            assertTrue(fixture.uploads.stagedPaths.isNotEmpty())
            assertEquals(fixture.uploads.stagedPaths, fixture.uploads.deletedPaths)
            assertTrue(fixture.uploads.existingPaths.isEmpty())

            // Retrying the same stale version must fail before staging another upload.
            fixture.uploads.beforeStage = { error("Stale Send reached upload preparation") }
            assertFailsWith<StaleEditException> { fixture.saveSend(file.sendId, edit) }
        }
    }
}
