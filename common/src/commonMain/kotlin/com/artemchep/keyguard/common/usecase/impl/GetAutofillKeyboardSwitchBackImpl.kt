package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetAutofillKeyboardSwitchBack
import kotlinx.coroutines.flow.distinctUntilChanged

class GetAutofillKeyboardSwitchBackImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetAutofillKeyboardSwitchBack {
    private val sharedFlow = settingsReadRepository.getAutofillKeyboardSwitchBack()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
