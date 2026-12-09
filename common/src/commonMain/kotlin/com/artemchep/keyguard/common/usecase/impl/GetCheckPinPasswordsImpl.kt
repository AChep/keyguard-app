package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetCheckPinPasswords
import kotlinx.coroutines.flow.distinctUntilChanged

class GetCheckPinPasswordsImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetCheckPinPasswords {
    private val sharedFlow = settingsReadRepository.getCheckPinPasswords()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
