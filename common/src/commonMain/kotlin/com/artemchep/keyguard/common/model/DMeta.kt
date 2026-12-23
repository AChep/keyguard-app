package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlin.time.Instant

data class DMeta(
    val accountId: AccountId,
    val lastSyncTimestamp: Instant? = null,
    val lastSyncResult: LastSyncResult? = null,
) : HasAccountId {
    override fun accountId(): String = accountId.id

    internal fun forProvider(type: AccountType): DMeta {
        val failure = lastSyncResult as? LastSyncResult.Failure ?: return this
        val compatible = when (failure.recovery) {
            SyncRecovery.SIGN_IN, SyncRecovery.REPLACE_CERTIFICATE ->
                type == AccountType.BITWARDEN
            SyncRecovery.RECONNECT_DRIVE, SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
            SyncRecovery.EDIT_WEBDAV, SyncRecovery.EDIT_S3,
            SyncRecovery.RESTORE_DATABASE_ACCESS -> type == AccountType.KEEPASS
            else -> true
        }
        return if (compatible) this else copy(
            lastSyncResult = failure.copy(recovery = SyncRecovery.REVIEW, reason = null),
        )
    }

    sealed interface LastSyncResult {
        data object Success : LastSyncResult

        data class Failure(
            val timestamp: Instant,
            val reason: String? = null,
            val recovery: SyncRecovery = SyncRecovery.RETRY,
            val cause: SyncFailureCause? = null,
        ) : LastSyncResult
    }
}
