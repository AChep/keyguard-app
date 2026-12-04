package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineMaxSize
import kotlinx.coroutines.flow.distinctUntilChanged

class GetAttachmentsOfflineMaxSizeImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetAttachmentsOfflineMaxSize {
    private val sharedFlow = settingsReadRepository.getAttachmentsOfflineMaxSize()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
