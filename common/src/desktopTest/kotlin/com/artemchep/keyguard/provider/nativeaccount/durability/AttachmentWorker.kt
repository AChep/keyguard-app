package com.artemchep.keyguard.provider.nativeaccount.durability

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.TEST_NOW
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobFetchReason
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.newCipherId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.testNativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.buffered
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.random.Random
import kotlin.time.Clock

internal const val FOUR_MIB = 4 * 1024 * 1024

internal fun attachmentBytes(size: Int): ByteArray = Random(size).nextBytes(size)

internal class AttachmentWorker(
    private val database: Database,
    private val root: Path,
    private val point: CrashPoint,
) {
    private val accountId = database.accountQueries.getIds().executeAsOne()
    private val manager = SerializedTestDatabaseManager(database)
    private val blobs = testNativeBlobStore(
        manager,
        root,
        clock = object : Clock {
            override fun now() = TEST_NOW
        },
    )

    fun seal() = runBlocking {
        val files = (FOUR_MIB - 1..FOUR_MIB + 1).map { size ->
            val input = Buffer().apply { write(attachmentBytes(size)) }
            val source = object : RawSource by input {
                override fun readAtMostTo(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (input.size < size / 2) point.reached(CrashPoint.MID_SEAL)
                    return input.readAtMostTo(sink, byteCount)
                }
            }
            source.buffered().use { blobs.seal(accountId, it) }
        }
        point.reached(CrashPoint.SEALED_RECORDED)
        val item = noteRow("Files").copy(
            attachments = files.map { file ->
                BitwardenCipher.Attachment.Remote(
                    id = newCipherId(),
                    url = file.url,
                    fileName = "${file.fileSize}.bin",
                    keyBase64 = file.keyBase64,
                    size = file.fileSize,
                )
            },
        )
        val change = NativeSave(listOf(NativeChange.NewItem(item)))
        database.transaction {
            check(testNativeAccountSave(manager).inTransaction(database, accountId, change) is NativeSaveAnswer.Saved)
            point.reached(CrashPoint.FILE_BEFORE_COMMIT)
        }
        // No release or cleanup has run yet.
        point.reached(CrashPoint.FILE_COMMITTED)
    }

    fun fetch() = runBlocking {
        val item = database.cipherQueries.get().executeAsList().single { it.data_.name == "Incoming" }
        val file = item.data_.attachments.single() as BitwardenCipher.Attachment.Remote
        val id = checkNotNull(nativeBlobIdOf(file.url))
        val bytes = root.resolve("incoming").readBytes()
        blobs.wantOnDemand(accountId, id)
        val fetch = checkNotNull(blobs.beginFetch(accountId, id, reason = NativeBlobFetchReason.Manual))
        check(fetch.received == 0L && bytes.size.toLong() == fetch.size)
        fetch.write(bytes.copyOfRange(0, FOUR_MIB - 1))
        point.reached(CrashPoint.FETCH_BELOW_LIMIT)
        fetch.write(bytes.copyOfRange(FOUR_MIB - 1, FOUR_MIB + 1))
        point.reached(CrashPoint.FETCH_ABOVE_LIMIT)
        fetch.write(bytes.copyOfRange(FOUR_MIB + 1, bytes.size))
        if (point == CrashPoint.FETCH_STAGED) {
            blobs.pauseFetch(fetch)
            point.reached(CrashPoint.FETCH_STAGED)
        }
        check(blobs.finishFetch(fetch))
        point.reached(CrashPoint.FETCH_HELD)
    }
}
