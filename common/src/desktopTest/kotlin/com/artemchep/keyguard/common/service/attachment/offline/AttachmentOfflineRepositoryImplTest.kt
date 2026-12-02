package com.artemchep.keyguard.common.service.attachment.offline

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.attachment.offline.impl.AttachmentOfflineRepositoryImpl
import com.artemchep.keyguard.common.service.download.DownloadInfoEntity
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestVaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.insertLocalCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.provider.keyguard.sync.assertMigratesToSchema
import com.artemchep.keyguard.provider.keyguard.sync.createWithEarlierTable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.time.Instant

class AttachmentOfflineRepositoryImplTest {
    // A pin belongs to an item, which belongs to an account.
    private val database = createUploadTestDatabase().apply {
        insertAccount(this, accountId = "account-1")
        insertLocalCipher(this, testBitwardenCipher(cipherId = "cipher", accountId = "account-1"))
    }

    private val repository = AttachmentOfflineRepositoryImpl(
        databaseManager = UploadTestVaultDatabaseManager(database),
        dispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `migration 34 creates the table the schema declares`() =
        assertMigratesToSchema(table = "attachmentOffline", version = 34, ::createVersion34)

    @Test
    fun `pinning twice keeps the first pin and its id`() = runTest {
        val first = pin()

        repository.insertIfAbsent(first).bind()
        repository.insertIfAbsent(pin(pinId = "other-pin")).bind()
        assertEquals(listOf(first), repository.getAll().bind())
        assertEquals(listOf(first), repository.getAllFlow().first())
    }

    @Test
    fun `a new copy replaces the previous one and clears the error`() = runTest {
        val pin = pin()
        repository.insertIfAbsent(pin).bind()
        repository.updateError(pin.tag, pin.pinId, ERROR).bind()

        val first = repository.updateCopy(pin.tag, pin.pinId, copy("file-1")).bind()
        val second = repository.updateCopy(pin.tag, pin.pinId, copy("file-2")).bind()

        assertEquals(pin.copy(error = ERROR), first)
        assertEquals(pin.copy(offlineCopy = copy("file-1")), second)
        assertEquals(pin.copy(offlineCopy = copy("file-2")), repository.getByTag(pin.tag).bind())
    }

    @Test
    fun `a copy made for another pin is not stored`() = runTest {
        val pin = pin()
        repository.insertIfAbsent(pin).bind()

        assertNull(repository.updateCopy(pin.tag, "other-pin", copy("file-1")).bind())
        assertNull(repository.updateCopy(TAG_UNPINNED, pin.pinId, copy("file-1")).bind())
        assertEquals(pin, repository.getByTag(pin.tag).bind())
    }

    @Test
    fun `clearing a copy forgets only that file, with its key`() = runTest {
        val pin = pin()
        repository.insertIfAbsent(pin).bind()
        repository.updateCopy(pin.tag, pin.pinId, copy("file-2")).bind()

        repository.clearCopy(pin.tag, fileId = "file-1").bind()
        assertEquals(pin.copy(offlineCopy = copy("file-2")), repository.getByTag(pin.tag).bind())

        repository.clearCopy(pin.tag, fileId = "file-2").bind()
        assertEquals(pin, repository.getByTag(pin.tag).bind())
        val row = database.attachmentOfflineQueries
            .getByTag(pin.localCipherId, pin.attachmentId)
            .executeAsOne()
        assertNull(row.keyBase64)
    }

    @Test
    fun `an error is set and cleared`() = runTest {
        val pin = pin()
        repository.insertIfAbsent(pin).bind()

        repository.updateError(pin.tag, pin.pinId, ERROR).bind()
        assertEquals(pin.copy(error = ERROR), repository.getByTag(pin.tag).bind())

        repository.updateError(pin.tag, pin.pinId, null).bind()
        assertEquals(pin, repository.getByTag(pin.tag).bind())
    }

    @Test
    fun `an error of another pin is not stored`() = runTest {
        val pin = pin()
        repository.insertIfAbsent(pin).bind()

        repository.updateError(pin.tag, "other-pin", ERROR).bind()
        assertEquals(pin, repository.getByTag(pin.tag).bind())

        repository.updateError(pin.tag, pin.pinId, ERROR).bind()
        repository.updateError(pin.tag, "other-pin", null).bind()
        assertEquals(pin.copy(error = ERROR), repository.getByTag(pin.tag).bind())
    }

    @Test
    fun `pins are removed by tag and listed by account`() = runTest {
        val a = pin(attachmentId = "a")
        val b = pin(attachmentId = "b")
        val c = pin(attachmentId = "c", accountId = "account-2")
        listOf(a, b, c).forEach { repository.insertIfAbsent(it).bind() }

        assertEquals(a, repository.removeByTag(a.tag).bind())
        assertNull(repository.removeByTag(a.tag).bind())
        assertEquals(listOf(b), repository.getByAccountId("account-1").bind())
        assertEquals(listOf(c), repository.getByAccountId("account-2").bind())
    }

    @Test
    fun `pins go with their item and with its account`() = runTest {
        insertLocalCipher(database, testBitwardenCipher(cipherId = "cipher-2", accountId = "account-1"))
        val a = pin(attachmentId = "a")
        val b = pin(attachmentId = "b").copy(localCipherId = "cipher-2")
        listOf(a, b).forEach { repository.insertIfAbsent(it).bind() }

        database.cipherQueries.deleteByCipherId("cipher")
        assertEquals(listOf(b), repository.getAll().bind())

        database.accountQueries.deleteByAccountId("account-1")
        assertEquals(emptyList(), repository.getAll().bind())
    }

    @Test
    fun `a pin needs its item`() = runTest {
        assertFails {
            repository.insertIfAbsent(pin().copy(localCipherId = "cipher-gone")).bind()
        }
        assertEquals(emptyList(), repository.getAll().bind())
    }

    /** The schema of version 34: the current one, without the offline attachments. */
    private fun createVersion34(driver: JdbcSqliteDriver) = createWithEarlierTable(
        driver = driver,
        table = "attachmentOffline",
    )
}

private val ERROR = DownloadInfoEntity.Error(code = 500, attempt = 2, message = "Server error")

private val TAG_UNPINNED = AttachmentOfflineEntity.Tag(
    localCipherId = "cipher",
    attachmentId = "unpinned",
)

private fun pin(
    attachmentId: String = "attachment",
    accountId: String = "account-1",
    pinId: String = "pin",
) = AttachmentOfflineEntity(
    localCipherId = "cipher",
    attachmentId = attachmentId,
    accountId = accountId,
    pinId = pinId,
    createdAt = Instant.fromEpochMilliseconds(1_000L),
)

private fun copy(
    fileId: String,
) = AttachmentOfflineEntity.Copy(
    fileId = fileId,
    keyBase64 = "key-of-$fileId",
    fingerprint = "bw:attachment:42",
    plainSize = 42L,
    cachedAt = Instant.fromEpochMilliseconds(2_000L),
)
