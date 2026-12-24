package com.artemchep.keyguard.common.model.create

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOptionalStringNullable
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.provider.bitwarden.usecase.util.canEdit

/** Only an explicitly versioned edit can fail with this outcome. Batch imports can still mint IDs. */
class StaleEditException : IllegalStateException("The item changed while editing.")

/** A null revision means the row was absent. A tombstone must match its exact revision. */
data class DeletedItem(
    val accountId: String,
    val id: String,
    val revision: Long?,
)

sealed interface VaultVersion

class MergeVersion(val sources: List<EditSource<DSecret, CipherVersion>>) : VaultVersion

data class CipherVersion(
    val accountId: String,
    val cipherId: String,
    val counter: Long,
) : VaultVersion {
    internal fun verify(
        current: BitwardenCipher?,
        revision: Long?,
        destination: String?,
    ) {
        if (current == null) throw StaleEditException()
        val sameItem = current.cipherId == cipherId && current.accountId == accountId && destination == accountId
        val writable = current.deletedDate == null && !current.service.deleted && current.service.canEdit()
        if (!sameItem || !writable || counter != revision) {
            throw StaleEditException()
        }
    }
}

/** The counter guards writes. Only the editor compares the two private password fields. */
class SendVersion internal constructor(
    send: BitwardenSend,
    val counter: Long,
) {
    val accountId = send.accountId
    val sendId = send.sendId
    private val password = send.password
    private val pendingPassword = send.changes?.passwordBase64 ?: BitwardenOptionalStringNullable.None

    internal fun verify(
        current: BitwardenSend?,
        revision: Long?,
        destination: String?,
    ) {
        if (current == null) throw StaleEditException()
        val sameItem = current.sendId == sendId && current.accountId == accountId && destination == accountId
        // A Send's deletedDate is its scheduled deletion, not a tombstone.
        val writable = !current.service.deleted && current.service.canEdit()
        if (!sameItem || !writable || counter != revision) {
            throw StaleEditException()
        }
    }

    internal fun sameCredential(other: SendVersion): Boolean =
        password == other.password && pendingPassword == other.pendingPassword
}

class EditSource<T, V>(
    val value: T,
    val version: V,
)
