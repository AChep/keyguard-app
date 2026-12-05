package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import kotlinx.coroutines.flow.Flow

/**
 * Emits the networks over which the setting to keep every attachment
 * offline downloads its copies.
 */
interface GetAttachmentsOfflineNetwork : () -> Flow<AttachmentsOfflineNetwork>
