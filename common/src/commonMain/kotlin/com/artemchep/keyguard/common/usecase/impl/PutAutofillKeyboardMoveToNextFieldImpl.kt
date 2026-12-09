package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutAutofillKeyboardMoveToNextField

class PutAutofillKeyboardMoveToNextFieldImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutAutofillKeyboardMoveToNextField {
    override fun invoke(moveToNextField: Boolean): IO<Unit> = settingsReadWriteRepository
        .setAutofillKeyboardMoveToNextField(moveToNextField)
}
