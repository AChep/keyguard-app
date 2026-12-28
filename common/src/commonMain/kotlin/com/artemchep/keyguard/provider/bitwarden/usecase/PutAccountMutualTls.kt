package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.isCustom

class AccountCertificateConflictException : IllegalStateException()
class AccountCertificateUnavailableException : IllegalStateException()

class PutAccountMutualTls(
    private val db: VaultDatabaseManager,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val queueSyncById: QueueSyncById,
) {
    /** Returns false if the certificate was saved but verification could not be scheduled. */
    operator fun invoke(
        accountId: AccountId,
        expected: BitwardenToken.Environment,
        replacement: ServerEnv.MutualTls?,
    ): IO<Boolean> = ioEffect {
        db.commitAccountRepair("PutAccountMutualTls", accountId, queueSyncById, markBackupAsDirty) { database ->
            val current = database.accountQueries.getByAccountId(accountId.id)
                .executeAsOneOrNull()?.data_ as? BitwardenToken
                ?: throw AccountCertificateUnavailableException()
            if (!current.env.back().isCustom()) throw AccountCertificateUnavailableException()
            if (current.env != expected) throw AccountCertificateConflictException()
            database.transaction {
                database.accountQueries.insert(
                    accountId = current.id,
                    data = current.copy(env = current.env.copy(mutualTls = replacement)),
                )
                val dao = database.metaQueries
                dao.getByAccountId(current.id).executeAsOneOrNull()?.data_?.let { meta ->
                    dao.insert(accountId = current.id, data = meta.copy(lastServerRevisionDate = null))
                }
            }
        }
    }
}
