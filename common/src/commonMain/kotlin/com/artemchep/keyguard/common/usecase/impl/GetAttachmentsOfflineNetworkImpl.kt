package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineNetwork
import kotlinx.coroutines.flow.distinctUntilChanged

class GetAttachmentsOfflineNetworkImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetAttachmentsOfflineNetwork {
    private val sharedFlow = settingsReadRepository.getAttachmentsOfflineNetwork()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
