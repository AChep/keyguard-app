package com.artemchep.keyguard.provider.nativeaccount.blob

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions

/** This device's rule and the existing requests it affects change in one transaction. */
class NativeAttachmentDownloadSettings(
    private val db: VaultDatabaseManager,
    private val crypto: NativeAccountCrypto,
    private val sessions: NativeSessions,
) {
    private companion object {
        const val TAG = "NativeAttachmentDownloadSettings"
    }

    suspend fun set(
        accountId: String,
        rule: NativeAttachmentDownloads,
    ) = db.mutate(TAG) { database ->
        database.transaction {
            val token = database.nativeAccountToken(accountId) ?: return@transaction
            if (token.attachmentDownloads == rule) return@transaction
            val updated = token.copy(attachmentDownloads = rule)
            database.accountQueries.insert(accountId = accountId, data = updated)
            NativeAccountStore(database, updated, Primitives(crypto)).refreshBlobDownloads()
            afterCommit { sessions.wakeBlobs(accountId) }
        }
    }.bind()
}
