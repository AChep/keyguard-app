package com.artemchep.keyguard.provider.nativeaccount.blob

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.NativeBlob
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobKeptBy

/** A user can only clear a temporary copy they reviewed, never a later download. */
internal data class NativeCacheEntry(
    val id: Id,
    val usedAt: Long?,
)

internal data class NativeStoredFile(
    val id: Id,
    val size: Long,
    val reason: Reason,
    val usedAt: Long?,
    val attachment: Attachment?,
) {
    enum class Reason { Original, Automatic, Offline, Kept, Cache, Other }

    data class Attachment(
        val itemId: String,
        val itemName: String?,
        val fileName: String?,
    )

    val cacheEntry: NativeCacheEntry?
        get() = if (reason == Reason.Cache) NativeCacheEntry(id, usedAt) else null
}

/** Count a shared file once. Only pass display metadata to the screen, never attachment keys. */
internal fun Database.nativeStoredFiles(
    accountId: String,
    held: List<NativeBlob>,
    ciphers: List<BitwardenCipher>,
): List<NativeStoredFile> {
    val kept = nativeCopyQueries.getKeptBlobs(accountId).executeAsList().mapTo(HashSet(), Id::of)
    val pins = attachmentOfflineQueries.getByAccountId(accountId).executeAsList()
    val offline = pins.mapNotNullTo(HashSet()) { it.nativeBlobId?.let(Id::of) }
    val requested = pins.mapTo(HashSet()) { it.localCipherId to it.attachmentId }
    val attachments = mutableMapOf<Id, NativeStoredFile.Attachment>()
    for (cipher in ciphers) {
        if (cipher.service.deleted || cipher.accountId != accountId) continue
        for (file in cipher.attachments.filterIsInstance<BitwardenCipher.Attachment.Remote>()) {
            val id = nativeBlobIdOf(file.url) ?: continue
            // A request also protects its file while the offline worker is verifying it.
            if (cipher.cipherId to file.id in requested) offline += id
            if (id !in attachments) {
                val visible = cipher.reprompt == BitwardenCipher.RepromptType.None
                val name = file.fileName.takeIf { visible && it.isNotBlank() }
                attachments[id] = NativeStoredFile.Attachment(cipher.cipherId, cipher.name, name)
            }
        }
    }
    return held.map { row ->
        val id = Id.of(row.blobId)
        val reason = when (id) {
            in kept -> NativeStoredFile.Reason.Kept
            in offline -> NativeStoredFile.Reason.Offline
            else -> row.reason()
        }
        NativeStoredFile(id, row.size, reason, row.usedAt, attachments[id])
    }
}

private fun NativeBlob.reason(): NativeStoredFile.Reason = when (keptBy) {
    NativeBlobKeptBy.PINNED -> NativeStoredFile.Reason.Original
    NativeBlobKeptBy.RULE -> NativeStoredFile.Reason.Automatic
    NativeBlobKeptBy.DEMAND -> NativeStoredFile.Reason.Cache
    else -> NativeStoredFile.Reason.Other
}
