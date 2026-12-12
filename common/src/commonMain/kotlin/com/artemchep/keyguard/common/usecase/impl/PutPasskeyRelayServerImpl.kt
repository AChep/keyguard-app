package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutPasskeyRelayServer

class PutPasskeyRelayServerImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutPasskeyRelayServer {
    override fun invoke(server: PasskeyRelayServer): IO<Unit> = settingsReadWriteRepository
        .setPasskeyRelayServer(server)
}
