package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetBrowserExtensionWebSocket
import kotlinx.coroutines.flow.distinctUntilChanged

class GetBrowserExtensionWebSocketImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetBrowserExtensionWebSocket {
    private val sharedFlow = settingsReadRepository.getBrowserExtensionWebSocket()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
