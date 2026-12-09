package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.SettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetAutofillKeyboardMoveToNextField
import kotlinx.coroutines.flow.distinctUntilChanged

class GetAutofillKeyboardMoveToNextFieldImpl(
    settingsReadRepository: SettingsReadRepository,
) : GetAutofillKeyboardMoveToNextField {
    private val sharedFlow = settingsReadRepository.getAutofillKeyboardMoveToNextField()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
