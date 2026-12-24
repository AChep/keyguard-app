package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.SendVersion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 */
interface GetSends : () -> Flow<List<DSend>> {
    /** Read-only sources cannot authorize a versioned update. */
    fun observeForEdit(accountId: String, id: String): Flow<EditSource<DSend, SendVersion>?> = flowOf(null)
}
