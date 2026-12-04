package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.DSyncStatus
import kotlinx.coroutines.flow.Flow

interface GetSyncStatus : () -> Flow<DSyncStatus>
