package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutBrowserExtensionWebSocket

class PutBrowserExtensionWebSocketImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutBrowserExtensionWebSocket {
    override fun invoke(enabled: Boolean): IO<Unit> = settingsReadWriteRepository
        .setBrowserExtensionWebSocket(enabled)
}
