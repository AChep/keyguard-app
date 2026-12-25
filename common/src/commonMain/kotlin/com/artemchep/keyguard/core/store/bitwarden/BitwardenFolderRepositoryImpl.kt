package com.artemchep.keyguard.core.store.bitwarden

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.service.database.DatabaseDispatcher
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenFolderRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

class BitwardenFolderRepositoryImpl(
    private val databaseManager: VaultDatabaseManager,
    private val dispatcher: CoroutineDispatcher,
) : BitwardenFolderRepository {
    override fun get(): Flow<List<BitwardenFolder>> = databaseManager
        .get()
        .asFlow()
        .flatMapLatest { db ->
            db.folderQueries
                .get()
                .asFlow()
                .mapToList(dispatcher)
                .map {
                    it.map { it.data_ }
                }
        }

    override fun getWithRevisions(): Flow<List<Pair<BitwardenFolder, Long>>> = databaseManager
        .get()
        .asFlow()
        .flatMapLatest { db ->
            db.folderQueries
                .get()
                .asFlow()
                .mapToList(dispatcher)
                .map { rows ->
                    rows.map { it.data_ to it.revision }
                }
        }

    override fun put(model: BitwardenFolder): IO<Unit> = databaseManager
        .get()
        .map {
            TODO()
        }
}
