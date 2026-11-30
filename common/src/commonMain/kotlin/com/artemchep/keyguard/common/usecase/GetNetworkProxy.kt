package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.NetworkProxyConfig
import kotlinx.coroutines.flow.Flow

interface GetNetworkProxy : () -> Flow<NetworkProxyConfig>
