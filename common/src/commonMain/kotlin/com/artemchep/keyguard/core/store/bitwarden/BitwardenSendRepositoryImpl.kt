package com.artemchep.keyguard.core.store.bitwarden

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.service.database.DatabaseDispatcher
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenSendRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BitwardenSendRepositoryImpl(
    private val databaseManager: VaultDatabaseManager,
    private val dispatcher: CoroutineDispatcher,
) : BitwardenSendRepository {
    override fun get(): Flow<List<BitwardenSend>> = databaseManager
        .get()
        .asFlow()
        .flatMapLatest { db ->
            db.sendQueries
                .get()
                .asFlow()
                .mapToList(dispatcher)
                .catch {
                }
                .map {
                    it.map { it.data_ }
                }
        }

    override fun observeForEdit(id: String) = databaseManager.get().asFlow()
        .flatMapLatest { db ->
            db.sendQueries.getBySendId(id).asFlow()
                .mapToOneOrNull(dispatcher)
                .map { row -> row?.let { it.data_ to it.dataRevCounter } }
        }

    override fun put(model: BitwardenSend): IO<Unit> = databaseManager
        .get()
        .effectMap(dispatcher) {
            it.sendQueries.insert(
                accountId = model.accountId,
                sendId = model.sendId,
                data = model,
            )
            Unit
        }
}
