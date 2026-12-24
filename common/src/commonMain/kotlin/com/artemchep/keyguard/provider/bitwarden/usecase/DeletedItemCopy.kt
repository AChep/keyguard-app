package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.usecase.util.canEdit

/** Check again inside the transaction, after any suspension to prepare uploads. */
internal fun Database.verifyDeletedCopy(
    id: String?,
    request: CreateRequest,
) {
    val original = request.copyOfDeleted ?: return
    val owner = requireNotNull(request.ownership)
    require(id == null && request.expectedVersion == null && request.merge == null)
    verifyDestination(original, owner.accountId)
    val row = cipherQueries.getByCipherId(original.id).executeAsOneOrNull()
    verifyRevision(row?.dataRevCounter, original)
    val previous = row?.data_
    if (previous == null) {
        if (owner.organizationId != null || owner.collectionIds.isNotEmpty()) throw StaleEditException()
        return
    }
    val removed = previous.deletedDate != null || previous.service.deleted
    val sameOwner = previous.accountId == original.accountId && previous.organizationId == owner.organizationId
    val writable = previous.service.canEdit() && previous.collectionIds == owner.collectionIds
    if (!removed || !sameOwner || !writable) throw StaleEditException()
    verifyCollections(previous)
}

internal fun Database.verifyDeletedCopy(
    id: String?,
    request: CreateSendRequest,
) {
    val original = request.copyOfDeleted ?: return
    require(id == null && request.expectedVersion == null)
    verifyDestination(original, request.ownership?.accountId)
    val row = sendQueries.getBySendId(original.id).executeAsOneOrNull()
    verifyRevision(row?.dataRevCounter, original)
    val previous = row?.data_ ?: return
    val removed = previous.service.deleted && previous.service.canEdit()
    if (previous.accountId != original.accountId || !removed) throw StaleEditException()
}

private fun verifyRevision(
    revision: Long?,
    original: DeletedItem,
) {
    if (revision != original.revision) throw StaleEditException()
}

private fun Database.verifyDestination(
    original: DeletedItem,
    accountId: String?,
) {
    if (accountId != original.accountId || accountQueries.getByAccountId(accountId).executeAsOneOrNull() == null) {
        throw StaleEditException()
    }
}
