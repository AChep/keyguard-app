package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineAll
import kotlinx.coroutines.flow.distinctUntilChanged

class GetAttachmentsOfflineAllImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetAttachmentsOfflineAll {
    private val sharedFlow = settingsReadRepository.getAttachmentsOfflineAll()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
