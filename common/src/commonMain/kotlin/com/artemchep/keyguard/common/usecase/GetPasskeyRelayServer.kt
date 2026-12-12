package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.model.PasskeyRelayServer
import kotlinx.coroutines.flow.Flow

interface GetPasskeyRelayServer : () -> Flow<PasskeyRelayServer>
