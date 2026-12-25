package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.time.Instant

/**
 * Writes the `meta` row of the account of [store], inside the caller's transaction: the account
 * was last judged at [now], and that went well, or this device can sync it no more. That is
 * worked out each time, as an update of the app ends one of the reasons with no statement taken.
 * The row of a failure keeps when the account last synced, and stays as it is while its cause
 * does: every save and every arrival comes here.
 */
internal fun writeNativeMeta(
    database: Database,
    store: NativeAccountStore,
    now: Instant,
) {
    val cause = when {
        store.isStopped() -> SyncFailureCause.DEVICE_REMOVED
        store.isBelowMinimum() -> SyncFailureCause.VAULT_TOO_NEW
        else -> null
    }
    val meta = if (cause != null) {
        val before = database.metaQueries.getByAccountId(store.accountId).executeAsOneOrNull()?.data_
        val failure = before?.lastSyncResult as? BitwardenMeta.LastSyncResult.Failure
        if (failure?.causeCode == cause.code) return
        BitwardenMeta(
            accountId = store.accountId,
            lastSyncTimestamp = before?.lastSyncTimestamp,
            lastSyncResult = BitwardenMeta.LastSyncResult.Failure(now, causeCode = cause.code),
        )
    } else {
        BitwardenMeta(
            accountId = store.accountId,
            lastSyncTimestamp = now,
            lastSyncResult = BitwardenMeta.LastSyncResult.Success,
        )
    }
    database.metaQueries.insert(accountId = store.accountId, data = meta)
}
