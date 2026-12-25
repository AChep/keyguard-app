package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest.Merge
import com.artemchep.keyguard.common.model.create.CreateRequest.Merge.PostAction
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.bitwarden.Cipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncDiffer
import com.artemchep.keyguard.provider.bitwarden.usecase.util.canDelete
import com.artemchep.keyguard.provider.bitwarden.usecase.util.withRevisionDate
import kotlin.time.Instant

/** Check the collection rows in the same transaction as the versioned write. */
internal fun Database.verifyEdit(
    version: CipherVersion,
    current: BitwardenCipher?,
    revision: Long?,
    destination: String?,
) {
    version.verify(current, revision, destination)
    verifyCollections(requireNotNull(current))
}

internal fun Database.verifyCollections(current: BitwardenCipher) {
    for (id in current.collectionIds) {
        val collection = collectionQueries.getByCollectionId(id).executeAsOneOrNull()?.data_
            ?: throw StaleEditException()
        val removed = collection.deletedDate != null || collection.service.deleted
        if (collection.accountId != current.accountId || collection.readOnly || removed) throw StaleEditException()
    }
}

/** Read every original, including those the user wants to keep. Never act on a route snapshot. */
internal fun Database.verifyMergeSources(
    merges: List<Merge>,
    destinations: Set<String?>,
): List<Pair<Cipher, PostAction?>> {
    val seen = mutableSetOf<String>()
    return merges.flatMap { merge ->
        require(merge.sources.size >= 2)
        merge.sources.map { source ->
            val id = source.value.id
            require(id !in destinations && seen.add(id)) { "Overlapping merge inputs" }
            val row = cipherQueries.getByCipherId(id).executeAsOneOrNull() ?: throw StaleEditException()
            verifyEdit(source.version, row.data_, row.dataRevCounter, source.value.accountId)
            if (merge.postAction == PostAction.TRASH && !row.data_.service.canDelete()) throw StaleEditException()
            row to merge.postAction
        }
    }
}

/** Runs inside the same transaction as creation, after any upload staging has finished. */
internal fun Database.applyMergeActions(
    merges: List<Merge>,
    destinations: Set<String?>,
    now: Instant,
    moveNative: (Cipher, PostAction) -> Boolean = { _, _ -> false },
): Set<AccountId> = verifyMergeSources(merges, destinations).mapNotNullTo(mutableSetOf()) { (row, action) ->
    if (action == null || moveNative(row, action)) return@mapNotNullTo null
    val cipher = row.data_
    val revision = SyncDiffer.localEditRevision(now, cipher.revisionDate, cipher.service.remote?.revisionDate)
    val updated = when (action) {
        PostAction.ARCHIVE -> cipher.takeIf { it.archivedDate == null }
            ?.copy(archivedDate = now)?.withRevisionDate(revision)

        // Bitwarden leaves the revision date unchanged when moving an item to trash.
        PostAction.TRASH -> cipher.copy(deletedDate = revision)
    } ?: return@mapNotNullTo null
    cipherQueries.insert(
        cipherId = updated.cipherId,
        accountId = updated.accountId,
        folderId = updated.folderId,
        data = updated,
        updatedAt = now,
    )
    AccountId(updated.accountId)
}
