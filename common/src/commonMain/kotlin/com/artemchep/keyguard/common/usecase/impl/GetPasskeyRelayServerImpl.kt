package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetPasskeyRelayServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class GetPasskeyRelayServerImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetPasskeyRelayServer {
    private val sharedFlow = settingsReadRepository.getPasskeyRelayServer()
        .map { it ?: PasskeyRelayServer.Google }
        .distinctUntilChanged()

    override fun invoke(): Flow<PasskeyRelayServer> = sharedFlow
}
