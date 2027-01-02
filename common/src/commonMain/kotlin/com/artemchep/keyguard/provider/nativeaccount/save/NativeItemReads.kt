package com.artemchep.keyguard.provider.nativeaccount.save

import app.cash.sqldelight.Query
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** One vault lock and statement snapshot per operation, shared by review, history and transfers. */
internal class NativeItemReads(
    private val db: VaultDatabaseManager,
    val primitives: Primitives,
    private val snapshots: NativeStatementSnapshots?,
) {
    fun <T> observe(
        accountId: String,
        failed: T,
        restricted: T,
        tables: (Database) -> List<Query<*>>,
        read: (Database, NativeAccountStore) -> T,
    ): Flow<T> = changes(accountId) { db ->
        listOf(
            db.collectionQueries.getByAccountId(accountId),
            db.cipherQueries.getCipherSnapshots(),
        ) + tables(db)
    }.map {
        runCatchingUnlessCancelled { locked(accountId, read) }
            .getOrElse { if (it is NativeItemChangedException) restricted else failed }
    }.catch { emit(failed) }.flowOn(Dispatchers.Default).distinctUntilChanged()

    /** Watch visibility and registration along with the tables a particular detail needs. */
    fun changes(
        accountId: String,
        tables: (Database) -> List<Query<*>>,
    ): Flow<Unit> = flow {
        val db = db.get().bind()
        val queries = listOf(
            db.nativeAccountStateQueries.getByAccountId(accountId),
            db.accountQueries.getByAccountId(accountId),
            db.profileQueries.getByAccountId(accountId),
        ) + tables(db)
        // Install one listener before the first read. A commit can change several tables,
        // but subscribing or committing should only request one refresh. Never run these queries.
        val changes = callbackFlow {
            val listener = Query.Listener { trySend(Unit) }
            try {
                queries.forEach { it.addListener(listener) }
                trySend(Unit)
                awaitClose()
            } finally {
                queries.forEach { it.removeListener(listener) }
            }
        }
        emitAll(changes.conflate())
    }

    suspend fun <T> locked(
        accountId: String,
        block: (Database, NativeAccountStore) -> T,
    ): T = db.mutate("NativeReview") { database ->
        val context = currentCoroutineContext()
        database.transactionWithResult {
            val token = database.nativeAccountToken(accountId)
            if (token == null) throw NativeItemChangedException()
            val store = NativeAccountStore(
                database,
                token,
                primitives,
                checkActive = { context.ensureActive() },
                shared = snapshots?.within(this),
            )
            block(database, store)
        }
    }.bind()
}
