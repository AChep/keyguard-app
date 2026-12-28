package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Why the native accounts of the vault do not sync, by their local ids, while the vault stays
 * unlocked. Not in the `meta` row: every local save and every arrival writes that row, which
 * would wipe the failure of a sync.
 */
class NativeSyncFailures {
    /** What keeps one account from syncing: each source writes its own part, and leaves the others. */
    private data class Entry(
        val run: BitwardenMeta.LastSyncResult.Failure? = null,
        val relay: BitwardenMeta.LastSyncResult.Failure? = null,
    )

    private val entries = MutableStateFlow<Map<String, Entry>>(emptyMap())

    /**
     * The failure of each account that has one, that of its last sync first; the first value comes
     * at once, also where none has.
     */
    val byAccount: Flow<Map<String, BitwardenMeta.LastSyncResult.Failure>> = entries
        .map { entries -> entries.mapNotNull { (id, entry) -> (entry.run ?: entry.relay)?.let { id to it } }.toMap() }
        .distinctUntilChanged()

    /** Why the last sync of the account [accountId] failed; null where it did not. */
    fun runFailure(accountId: String): Flow<BitwardenMeta.LastSyncResult.Failure?> = entries
        .map { it[accountId]?.run }
        .distinctUntilChanged()

    /**
     * Why the link of the account [accountId] has not reached the relay for a while; null until
     * then, once it does, and while no link runs.
     */
    fun relayFailure(accountId: String): Flow<SyncFailureCause?> = entries
        .map { SyncFailureCause.decode(it[accountId]?.relay?.causeCode) }
        .distinctUntilChanged()

    /** Keeps how the last sync of the account [accountId] ended: with [failure], or well where it is null. */
    internal fun recordRun(
        accountId: String,
        failure: BitwardenMeta.LastSyncResult.Failure?,
    ) = update(accountId) { it.copy(run = failure) }

    /** Keeps why the link of the account [accountId] is out of the relay's reach; null where it is not. */
    internal fun recordRelay(
        accountId: String,
        failure: BitwardenMeta.LastSyncResult.Failure?,
    ) = update(accountId) { it.copy(relay = failure) }

    private fun update(
        accountId: String,
        change: (Entry) -> Entry,
    ) {
        entries.update { it + (accountId to change(it[accountId] ?: Entry())) }
    }
}
