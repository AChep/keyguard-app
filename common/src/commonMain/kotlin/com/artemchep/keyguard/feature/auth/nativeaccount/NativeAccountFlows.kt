package com.artemchep.keyguard.feature.auth.nativeaccount

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal suspend fun VaultDatabaseManager.nativeTokenFlow(accountId: String): Flow<NativeAccountToken?> =
    get().bind().accountQueries.getByAccountId(accountId).asFlow()
        .mapToOneOrNull(Dispatchers.IO)
        .map { it?.data_ as? NativeAccountToken }
