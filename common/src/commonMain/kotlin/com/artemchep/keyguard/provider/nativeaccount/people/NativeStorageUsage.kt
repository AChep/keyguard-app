package com.artemchep.keyguard.provider.nativeaccount.people

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.util.flow.debounceAfterFirst
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingSize
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeStoredFile
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeStoredFiles
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlin.time.Duration.Companion.milliseconds

/**
 * What a native account takes on this device, in bytes as stored, for a screen.
 *
 * @property items the statements, the headers and the payloads it holds: its items and their history.
 * @property files the blob files it holds, [fileCount] of them.
 * @property waiting what waits in its inbox.
 * @property elsewhere the files its items list whose blobs this device does not hold: only other
 * devices hold them. [elsewhereBytes] is their size as the items list it.
 */
data class NativeStorage(
    val items: Long,
    val files: Long,
    val fileCount: Int,
    val waiting: Long,
    val elsewhere: Int,
    val elsewhereBytes: Long,
    val statements: PairingSize = PairingSize(0, 0),
    val recoveryBoxes: PairingSize = PairingSize(0, 0),
) {
    /** What the account takes on this device. */
    val total: Long get() = items + files + waiting
}

internal data class NativeStorageDetails(
    val usage: NativeStorage,
    val downloads: NativeAttachmentDownloads,
    val files: List<NativeStoredFile>,
)

/**
 * What the native accounts of the vault take on this device ([usage]), read under the vault's
 * lock. Nothing here changes anything.
 */
class NativeStorageUsage(private val db: VaultDatabaseManager) {
    private companion object {
        const val TAG = "NativeStorageUsage"

        /** How long the tables stay quiet before they are read again: a sync commits in bursts. */
        val READ_PAUSE = 300.milliseconds
    }

    /**
     * What the account [accountId], by its local id, takes on this device, each time its tables
     * or its rows change; read at once, then once the commits of a sync pause. Null where it is
     * not a native account here, or one in an unsupported format.
     */
    fun usage(accountId: String): Flow<NativeStorage?> = observe(accountId, includeFiles = false)
        .map { it?.usage }
        .distinctUntilChanged()

    internal fun details(accountId: String): Flow<NativeStorageDetails?> = observe(accountId, includeFiles = true)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observe(
        accountId: String,
        includeFiles: Boolean,
    ): Flow<NativeStorageDetails?> = flow { emit(db.get().bind()) }
        .flatMapLatest { database ->
            val usage = merge(
                database.nativeStatementQueries.getHeldSize(accountId).asFlow(),
                database.nativeBoxQueries.getPairingSize(accountId).asFlow(),
                database.nativeEntryQueries.getHeldSize(accountId).asFlow(),
                database.nativePayloadQueries.getHeldSize(accountId).asFlow(),
                database.nativeInboxQueries.getHeldSize(accountId).asFlow(),
                database.nativeBlobQueries.getSizeByState(accountId).asFlow(),
                database.cipherQueries.getDataNamingNativeBlobs(accountId).asFlow(),
            )
            val changes = if (includeFiles) {
                merge(
                    usage,
                    database.attachmentOfflineQueries.getByAccountId(accountId).asFlow(),
                    database.nativeCopyQueries.getKeptBlobs(accountId).asFlow(),
                    database.accountQueries.getByAccountId(accountId).asFlow(),
                )
            } else {
                usage
            }
            changes.conflate()
                // The rows of every account share one table: another account's sync wakes it too.
                .debounceAfterFirst(READ_PAUSE)
                // Under the vault's lock, as every other read of the account.
                .map { db.mutate(TAG) { it.transactionWithResult { read(it, accountId, includeFiles) } }.bind() }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    private fun read(
        database: Database,
        accountId: String,
        includeFiles: Boolean,
    ): NativeStorageDetails? {
        val token = database.nativeAccountToken(accountId)
            ?: return null
        val statements = database.nativeStatementQueries.getHeldSize(accountId).executeAsOne()
        val boxes = database.nativeBoxQueries.getPairingSize(accountId).executeAsOne()
        val items = statements.storedBytes +
            database.nativeEntryQueries.getHeldSize(accountId).executeAsOne() +
            database.nativePayloadQueries.getHeldSize(accountId).executeAsOne()
        val waiting = database.nativeInboxQueries.getHeldSize(accountId).executeAsOne()
        val held = database.nativeBlobQueries.getSizeByState(accountId).executeAsList()
            .firstOrNull { it.state == NativeBlobState.HELD }
        val files = database.nativeBlobQueries.getByState(accountId, NativeBlobState.HELD).executeAsList()
        val heldIds = files.mapTo(HashSet()) { Id.of(it.blobId) }
        // The files the rows list, each blob once: a row shows its item as it is now.
        val ciphers = database.cipherQueries.getDataNamingNativeBlobs(accountId).executeAsList()
        val elsewhere = ciphers
            .flatMap { it.attachments }
            .filterIsInstance<BitwardenCipher.Attachment.Remote>()
            .mapNotNull { attachment -> nativeBlobIdOf(attachment.url)?.let { it to attachment.size } }
            .distinctBy { (id, _) -> id }
            .filter { (id, _) -> id !in heldIds }
        val usage = NativeStorage(
            items = items.toLong(),
            files = held?.bytes?.toLong() ?: 0L,
            fileCount = held?.blobs?.toInt() ?: 0,
            waiting = waiting.toLong(),
            elsewhere = elsewhere.size,
            elsewhereBytes = elsewhere.sumOf { (_, size) -> size },
            statements = PairingSize(statements.pairingCount, statements.pairingBytes.toLong()),
            recoveryBoxes = PairingSize(boxes.boxes, boxes.bytes.toLong()),
        )
        return NativeStorageDetails(
            usage = usage,
            downloads = token.attachmentDownloads,
            files = if (includeFiles) database.nativeStoredFiles(accountId, files, ciphers) else emptyList(),
        )
    }
}
