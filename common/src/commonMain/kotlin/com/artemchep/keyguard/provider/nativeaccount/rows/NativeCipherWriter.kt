package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.bitwarden.GetRebuiltCipher
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore

/**
 * Both live and kept rows have to draw a revision, even if only hidden fields changed.
 * During a batch SQLite compares the projected row to the stored bytes. An exact match
 * needs no decoding or index updates. Any local fields make the comparison miss, so
 * the same input checks as an ordinary write decide whether they survive.
 */
internal fun Database.writeNativeCipher(
    store: NativeAccountStore,
    projected: BitwardenCipher,
    batchedRevision: Long?,
    written: NativeRowsWritten?,
): String? {
    val accountId = store.accountId
    val id = projected.cipherId
    val queries = cipherQueries
    val held = if (batchedRevision != null) {
        queries.getRebuiltCipher(accountId, projected.folderId, projected.revisionDate, projected, id)
            .executeAsOneOrNull()
    } else {
        queries.getByCipherId(id).executeAsOneOrNull()?.let { GetRebuiltCipher(it.accountId, it.data_) }
    }
    if (held != null && held.accountId != accountId) return null
    val revision = batchedRevision ?: store.drawRevision()
    val row = held?.data_?.let(projected::withLocalFields) ?: projected
    when {
        held == null -> queries.insertNewWithRevision(id, accountId, row.folderId, row, row.revisionDate, revision)
        held.data_ == null -> queries.updateRebuiltRevision(revision, accountId, id)
        else -> queries.updateWithRevision(row.folderId, row, row.revisionDate, revision, accountId, id)
    }
    written?.recordCipher(row, revision)
    return id
}
