package com.artemchep.keyguard.feature.auth

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.canSyncAccount
import com.artemchep.keyguard.feature.auth.AccountViewState.Content.Data.PrimaryAction
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import kotlin.time.Instant

/** The last successful sync remains visible when the next attempt fails. */
@Immutable
data class AccountSyncState(
    val status: Status,
    val lastSyncedAt: Instant?,
    val subtitle: String?,
    /** Fixes what the last sync failed on; offered in place of [onSync]. */
    val repair: PrimaryAction? = null,
    /** Syncs the account; `null` while it syncs, or where another sync cannot help. */
    val onSync: (() -> Unit)?,
) {
    enum class Status { New, Synced, Syncing, Failed, SignIn }
}

/** @param repair what fixes the failure of [meta], where this device can. */
internal fun accountSyncState(
    type: AccountType,
    meta: DMeta?,
    syncing: Boolean,
    subtitle: String?,
    repair: PrimaryAction?,
    onSync: () -> Unit,
): AccountSyncState? {
    if (type == AccountType.NATIVE) return null
    val failure = meta?.lastSyncResult as? DMeta.LastSyncResult.Failure
    val status = when {
        syncing -> AccountSyncState.Status.Syncing
        failure?.recovery == SyncRecovery.SIGN_IN -> AccountSyncState.Status.SignIn
        failure != null -> AccountSyncState.Status.Failed
        meta?.lastSyncTimestamp == null -> AccountSyncState.Status.New
        else -> AccountSyncState.Status.Synced
    }
    return AccountSyncState(
        status = status,
        lastSyncedAt = meta?.lastSyncTimestamp,
        subtitle = subtitle,
        repair = repair.takeIf { failure != null && !syncing },
        onSync = onSync.takeIf { canSyncAccount(syncing, failure?.recovery) },
    )
}

/**
 * Whether the rows say why the last sync of [meta] failed. The hero of a native account says it
 * itself, and so does the notice of a format, or an account, this version of the app is too old for.
 */
internal fun showsSyncFailure(
    meta: DMeta,
    nativeHeroShown: Boolean,
    nativeNoticeShown: Boolean,
): Boolean {
    val cause = (meta.lastSyncResult as? DMeta.LastSyncResult.Failure)?.cause
    val noticed = cause == SyncFailureCause.VAULT_FORMAT || cause == SyncFailureCause.VAULT_TOO_NEW
    return !nativeHeroShown && !(nativeNoticeShown && noticed)
}

/**
 * When the rows say the account last synced. For a native account [meta] has when its rows were
 * last written, not when it last met a device: the hero says that instead.
 */
internal fun shownLastSync(
    type: AccountType?,
    meta: DMeta?,
): Instant? = meta?.lastSyncTimestamp?.takeIf { type != AccountType.NATIVE }
