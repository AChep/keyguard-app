package com.artemchep.keyguard.provider.bitwarden.mapper

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta

fun BitwardenMeta.toDomain(): DMeta = toDomain(driveAvailable = true)

internal fun BitwardenMeta.toDomain(
    driveAvailable: Boolean,
): DMeta = DMeta(
    accountId = AccountId(accountId),
    lastSyncTimestamp = lastSyncTimestamp,
    lastSyncResult = when (val result = lastSyncResult) {
        is BitwardenMeta.LastSyncResult.Failure -> {
            val cause = SyncFailureCause.decode(result.causeCode)
            DMeta.LastSyncResult.Failure(
                timestamp = result.timestamp,
                reason = result.reason.takeIf { cause == null },
                recovery = if (!driveAvailable && cause == SyncFailureCause.DRIVE_AUTHORIZATION) {
                    SyncRecovery.REVIEW
                } else {
                    recovery(result, cause)
                },
                cause = cause,
            )
        }
        null -> null
        BitwardenMeta.LastSyncResult.Success -> DMeta.LastSyncResult.Success
    },
)

private fun recovery(
    failure: BitwardenMeta.LastSyncResult.Failure,
    cause: SyncFailureCause?,
): SyncRecovery = when {
    cause == SyncFailureCause.UNTRUSTED_PROFILE ->
        SyncRecovery.REVIEW
    cause == SyncFailureCause.DRIVE_UNAVAILABLE -> SyncRecovery.REVIEW
    cause == SyncFailureCause.VAULT_FORMAT || cause == SyncFailureCause.VAULT_TOO_NEW -> SyncRecovery.REVIEW
    cause == SyncFailureCause.DEVICE_REMOVED -> SyncRecovery.REVIEW
    cause == SyncFailureCause.UNKNOWN -> SyncRecovery.REVIEW
    failure.needsSignIn -> SyncRecovery.SIGN_IN
    cause == SyncFailureCause.FILE_DENIED || cause == SyncFailureCause.FILE_MISSING ->
        SyncRecovery.RESTORE_DATABASE_ACCESS
    // Keep the old precedence only for records without an authoritative code.
    cause == null && failure.requiresFileAccess -> SyncRecovery.RESTORE_DATABASE_ACCESS
    else -> cause.repairAction() ?: SyncRecovery.RETRY
}

private fun SyncFailureCause?.repairAction(): SyncRecovery? = when (this) {
    // Another try meets the same relay.
    SyncFailureCause.RELAY_INCOMPATIBLE -> SyncRecovery.REVIEW
    SyncFailureCause.CERTIFICATE_MISSING -> SyncRecovery.REPLACE_CERTIFICATE
    SyncFailureCause.DRIVE_AUTHORIZATION -> SyncRecovery.RECONNECT_DRIVE
    SyncFailureCause.DATABASE_CREDENTIALS -> SyncRecovery.UPDATE_DATABASE_CREDENTIALS
    SyncFailureCause.WEBDAV_AUTHORIZATION -> SyncRecovery.EDIT_WEBDAV
    SyncFailureCause.S3_AUTHORIZATION,
    SyncFailureCause.S3_ACCESS_DENIED,
    SyncFailureCause.S3_REGION -> SyncRecovery.EDIT_S3
    else -> null
}

/** Newer records may omit the legacy flags. A code always wins over a conflicting flag. */
internal val BitwardenMeta.LastSyncResult.Failure.needsSignIn: Boolean
    get() = SyncFailureCause.decode(causeCode)?.needsSignIn ?: requiresAuthentication
