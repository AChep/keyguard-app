package com.artemchep.keyguard.provider.nativeaccount.link

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Holds the link of every native account in a supported format that this device is enrolled in, while
 * the app is in the foreground and the vault is unlocked, as accounts
 * are added and removed. Each link observes its own storage setting across all leases.
 */
class NativeLinkWorker(
    private val db: VaultDatabaseManager,
    private val links: NativeLinks,
    private val cleanup: NativeAccountCleanup,
) {
    fun launch(scope: CoroutineScope): Job = scope.launch {
        launch { cleanup.watchApprovals() }
        val held = mutableMapOf<String, Job>()
        accounts().collect { accounts ->
            (held.keys - accounts).forEach { id -> held.remove(id)?.cancelAndJoin() }
            (accounts - held.keys).forEach { id -> held[id] = launch { links.hold(id) } }
        }
    }

    /** The local ids of the accounts that may have a link, as they change. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun accounts(): Flow<Set<String>> = db.get()
        .asFlow()
        .flatMapLatest { database ->
            database.accountQueries
                .get()
                .asFlow()
                .map { query ->
                    query.executeAsList()
                        .mapNotNull { row ->
                            val token = (row.data_ as? NativeAccountToken)?.takeIf { it.isLinkable }
                            token?.let { row.accountId }
                        }
                        .toSet()
                }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
}
