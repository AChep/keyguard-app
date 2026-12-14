package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.UnlockAvailability
import kotlinx.coroutines.flow.Flow

interface GetUnlockAvailability : () -> Flow<UnlockAvailability>
