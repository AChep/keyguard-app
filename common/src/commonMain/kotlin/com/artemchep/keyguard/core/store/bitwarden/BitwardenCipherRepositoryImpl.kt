package com.artemchep.keyguard.core.store.bitwarden

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.artemchep.keyguard.common.exception.NativeAccountNotSupportedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.service.database.DatabaseDispatcher
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

class BitwardenCipherRepositoryImpl(
    private val databaseManager: VaultDatabaseManager,
    private val dispatcher: CoroutineDispatcher,
) : BitwardenCipherRepository {
    override fun get(): Flow<List<BitwardenCipher>> = databaseManager
        .get()
        .asFlow()
        .flatMapLatest { db ->
            db.cipherQueries
                .get()
                .asFlow()
                .mapToList(dispatcher)
                .catch {
                }
                .map {
                    it.map { it.data_ }
                }
        }

    override fun getById(id: String): IO<BitwardenCipher?> = databaseManager
        .get()
        .effectMap(dispatcher) { db ->
            val query = db.cipherQueries
                .getByCipherId(id)
            query
                .executeAsOneOrNull()
                ?.data_
        }

    override fun put(model: BitwardenCipher): IO<Unit> = databaseManager
        .get()
        .effectMap(dispatcher) {
            // Only a native account's save writes its rows.
            if (it.nativeAccountIds(listOf(model.accountId)).isNotEmpty()) {
                throw NativeAccountNotSupportedException()
            }
            it.cipherQueries.insert(
                accountId = model.accountId,
                cipherId = model.cipherId,
                folderId = null,
                data = model,
                updatedAt = model.revisionDate,
            )
        }
}
