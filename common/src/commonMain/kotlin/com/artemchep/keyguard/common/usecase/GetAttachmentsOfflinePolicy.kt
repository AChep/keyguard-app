package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import kotlinx.coroutines.flow.Flow

/**
 * Emits the setting that keeps every attachment offline, with
 * its maximum size.
 */
interface GetAttachmentsOfflinePolicy : () -> Flow<AttachmentsOfflineAll>
