package com.artemchep.keyguard.provider.nativeaccount.people

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingSize
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_BLOB_SCHEME
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobKeptBy
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What a native account takes on this device: the bytes of its items and their history, of the
 * blob files it holds, and of what waits in its inbox; and the files its rows list that only
 * other devices hold. Each of one account only, and read again as the tables change.
 */
class NativeStorageUsageTest {
    @Test
    fun `pairing excludes beside and void statements and counts boxes separately`() = runBlocking {
        val a = firstDevice("A")
        val before = assertNotNull(a.usage())
        a.locked { database ->
            val rows = database.nativeStatementQueries.getByAccountId(a.accountId).executeAsList()
            val source = rows.first()
            for (state in listOf("beside", "void")) {
                database.nativeStatementQueries.insert(
                    source.copy(
                        statementId = state.encodeToByteArray(),
                        state = state,
                        bytes = if (state == "beside") ByteArray(123) else null,
                    ),
                )
            }
            database.nativeBoxQueries.insert(a.accountId, byteArrayOf(7), ByteArray(456))
        }
        val after = assertNotNull(a.usage())
        assertEquals(before.items + 123, after.items)
        assertEquals(before.statements, after.statements)
        assertEquals(before.recoveryBoxes.count + 1, after.recoveryBoxes.count)
        assertEquals(before.recoveryBoxes.bytes + 456, after.recoveryBoxes.bytes)
    }

    @Test
    fun `items and history, held files and what waits are summed, each of its own rows`() = runBlocking {
        val a = firstDevice("A")
        a.saved(NativeChange.NewItem(noteRow("One", notes = "Some notes")))
        a.saved(NativeChange.NewItem(noteRow("Two")))
        val held = byteArrayOf(1).blobId()
        a.locked { database ->
            database.storageBlob(a.accountId, held, size = 100, state = NativeBlobState.HELD)
            database.storageBlob(a.accountId, byteArrayOf(2).blobId(), size = 200, state = NativeBlobState.HELD)
            // Not here yet: no file to count.
            database.storageBlob(a.accountId, byteArrayOf(3).blobId(), size = 50, state = NativeBlobState.WANTED)
            database.storageInbox(a.accountId, byteArrayOf(1), bytes = 10, payload = 20, deviceAdd = null)
            database.storageInbox(a.accountId, byteArrayOf(2), bytes = 5, payload = null, deviceAdd = 7)
        }

        val storage = assertNotNull(a.usage())
        val items = a.heldItemBytes()
        assertTrue(items > 0, "The account holds statements, headers and payloads.")
        assertEquals(
            NativeStorage(
                items = items,
                files = 300,
                fileCount = 2,
                waiting = 42,
                elsewhere = 0,
                elsewhereBytes = 0,
                statements = a.locked { database ->
                    val rows = database.nativeStatementQueries.getByAccountId(a.accountId).executeAsList()
                    PairingSize(rows.size.toLong(), rows.sumOf { checkNotNull(it.bytes).size.toLong() })
                },
                recoveryBoxes = a.locked { database ->
                    val rows = database.nativeBoxQueries.getByAccountId(a.accountId).executeAsList()
                    PairingSize(rows.size.toLong(), rows.sumOf { it.size.toLong() })
                },
            ),
            storage,
        )
        assertEquals(items + 300 + 42, storage.total)
    }

    @Test
    fun `a file the rows list with no blob held here is only on other devices, each blob once`() = runBlocking {
        val a = firstDevice("A")
        val held = byteArrayOf(1).blobId()
        val wanted = byteArrayOf(2).blobId()
        val missing = byteArrayOf(3).blobId()
        a.locked { database ->
            database.storageBlob(a.accountId, held, size = 116, state = NativeBlobState.HELD)
            database.storageBlob(a.accountId, wanted, size = 1_016, state = NativeBlobState.WANTED)
            database.storageRow(
                a.accountId,
                storageAttachment(held, size = 100),
                storageAttachment(wanted, size = 1_000),
                // Named twice: one file.
                storageAttachment(missing, size = 5_000),
                storageAttachment(missing, size = 5_000),
                // No blob's.
                BitwardenCipher.Attachment.Remote(
                    id = "web",
                    url = "https://example.com/a",
                    fileName = "a",
                    size = 9,
                ),
            )
            database.storageRow(a.accountId, storageAttachment(missing, size = 5_000))
        }
        val storage = assertNotNull(a.usage())
        assertEquals(1, storage.fileCount)
        assertEquals(116, storage.files)
        assertEquals(2, storage.elsewhere)
        assertEquals(6_000, storage.elsewhereBytes)
    }

    @Test
    fun `a file comes to the other device, and is no longer only on this one`() = runBlocking {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val file = Random(1).nextBytes(12)
        a.addItemWithFile("Files", file)
        // B takes the item and not its blob: A hands out none.
        a.blobsOn = false
        a.restart()
        settle(listOf(a, b))
        val before = assertNotNull(b.usage())
        assertEquals(0, before.fileCount)
        assertEquals(1, before.elsewhere)
        assertEquals(file.size.toLong(), before.elsewhereBytes)
        // A holds what it added.
        val own = assertNotNull(a.usage())
        assertEquals(1, own.fileCount)
        assertEquals(nativeBlobStoredSize(file.size.toLong()), own.files)
        assertEquals(0, own.elsewhere)

        a.blobsOn = true
        a.restart()
        b.restart()
        settle(listOf(a, b))
        val after = withTimeout(30.seconds) {
            NativeStorageUsage(b.manager).usage(b.accountId).first { it?.elsewhere == 0 }
        }
        assertEquals(1, assertNotNull(after).fileCount)
        assertEquals(nativeBlobStoredSize(file.size.toLong()), after.files)
    }

    @Test
    fun `the rows of another account in the same vault are not counted`() = runBlocking {
        val a = firstDevice("A")
        val before = assertNotNull(a.usage())
        // A second account on the same database, with files, waits and rows of its own.
        val other = newTestNativeAccount(driver = a.driver, schema = false)
        a.locked { database ->
            database.storageBlob(other.accountId, byteArrayOf(1).blobId(), size = 100, state = NativeBlobState.HELD)
            database.storageInbox(other.accountId, byteArrayOf(1), bytes = 10, payload = null, deviceAdd = null)
            database.storageRow(other.accountId, storageAttachment(byteArrayOf(2).blobId(), size = 10))
        }
        assertEquals(before, a.usage())

        val theirs = assertNotNull(NativeStorageUsage(a.manager).usage(other.accountId).first())
        assertEquals(1, theirs.fileCount)
        assertEquals(10, theirs.waiting)
        assertEquals(1, theirs.elsewhere)
    }

    @Test
    fun `an account that is not here takes nothing`() = runBlocking {
        val a = firstDevice("A")
        assertNull(withTimeout(30.seconds) { NativeStorageUsage(a.manager).usage("no such account").first() })
    }

    @Test
    fun `storage usage skips an unsupported account format`() = runBlocking {
        val a = firstDevice("A")
        a.locked { database ->
            val token = database.accountQueries.getByAccountId(a.accountId).executeAsOne().data_ as NativeAccountToken
            database.accountQueries.insert(accountId = a.accountId, data = token.copy(format = 2uL))
        }
        assertNull(a.usage())
    }

    @Test
    fun `what waits shows again as it arrives`() = runBlocking<Unit> {
        val a = firstDevice("A")
        val usage = NativeStorageUsage(a.manager).usage(a.accountId)
        assertEquals(0, assertNotNull(withTimeout(30.seconds) { usage.first() }).waiting)
        a.locked { database ->
            database.storageInbox(a.accountId, byteArrayOf(1), bytes = 3, payload = 4, deviceAdd = 5)
        }
        withTimeout(30.seconds) { usage.first { it?.waiting == 12L } }
    }

    // ---------------------------------------------------------------- helpers

    private fun SyncDevice.usage(): NativeStorage? = runBlocking {
        withTimeout(30.seconds) { NativeStorageUsage(manager).usage(accountId).first() }
    }

    /** The bytes of the statements, headers and payloads the device holds, read row by row. */
    private fun SyncDevice.heldItemBytes(): Long = locked { database ->
        val statements = database.nativeStatementQueries.getByAccountId(accountId).executeAsList()
            .sumOf { it.bytes?.size?.toLong() ?: 0L }
        val entries = database.nativeEntryQueries.getByAccountId(accountId).executeAsList()
            .sumOf { it.bytes.size.toLong() }
        val payloads = database.nativePayloadQueries.getStates(accountId).executeAsList()
            .sumOf { row ->
                database.nativePayloadQueries.getByEntryId(accountId, row.entryId).executeAsOne()
                    .bytes?.size?.toLong() ?: 0L
            }
        statements + entries + payloads
    }

    /** Seals [bytes] on this device and saves a new item that lists it. */
    private fun SyncDevice.addItemWithFile(
        name: String,
        bytes: ByteArray,
    ) {
        val sealed = runBlocking { blobs.seal(accountId, Buffer().apply { write(bytes) }) }
        val row = noteRow(name).copy(
            attachments = listOf(
                BitwardenCipher.Attachment.Remote(
                    id = newCipherId(),
                    url = sealed.url,
                    fileName = "$name.bin",
                    keyBase64 = sealed.keyBase64,
                    size = sealed.fileSize,
                ),
            ),
        )
        saved(NativeChange.NewItem(row))
        blobs.release(listOf(sealed))
        sealed.fileKey.fill(0)
    }
}

/** TEST ONLY: a blob id of 32 bytes, from [this] seed. */
internal fun ByteArray.blobId(): ByteArray = ByteArray(BLOB_ID_SIZE) { this[it % size] }

private const val BLOB_ID_SIZE = 32

/** TEST ONLY: an attachment of [size] bytes whose `url` names the blob [blobId]. */
internal fun storageAttachment(
    blobId: ByteArray,
    size: Long,
): BitwardenCipher.Attachment.Remote {
    val url = NATIVE_BLOB_SCHEME + blobId.toHexString()
    checkNotNull(nativeBlobIdOf(url))
    return BitwardenCipher.Attachment.Remote(id = newCipherId(), url = url, fileName = "file", size = size)
}

/** TEST ONLY: a row of the blob [blobId] of the account [accountId], with no file. */
internal fun Database.storageBlob(
    accountId: String,
    blobId: ByteArray,
    size: Long,
    state: String,
) = nativeBlobQueries.insert(
    accountId = accountId,
    blobId = blobId,
    size = size,
    state = state,
    keptBy = NativeBlobKeptBy.RULE,
)

/** TEST ONLY: an object that waits in the inbox of the account [accountId], of the sizes given. */
internal fun Database.storageInbox(
    accountId: String,
    objectId: ByteArray,
    bytes: Int,
    payload: Int?,
    deviceAdd: Int?,
) = nativeInboxQueries.insert(
    accountId = accountId,
    giver = byteArrayOf(9),
    kind = "entry",
    objectId = objectId,
    bytes = ByteArray(bytes),
    payload = payload?.let(::ByteArray),
    deviceAdd = deviceAdd?.let(::ByteArray),
    removals = "{}",
    asked = 0,
    receivedAt = 0,
)

/** TEST ONLY: a row of the account [accountId] that lists [attachments], written by hand. */
internal fun Database.storageRow(
    accountId: String,
    vararg attachments: BitwardenCipher.Attachment,
) {
    val row = noteRow("Files").copy(accountId = accountId, attachments = attachments.toList())
    cipherQueries.insert(
        cipherId = row.cipherId,
        accountId = accountId,
        folderId = null,
        data = row,
        updatedAt = Instant.fromEpochMilliseconds(0),
    )
}
