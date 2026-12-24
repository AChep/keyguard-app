package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutAutofillKeyboardSwitchBack

class PutAutofillKeyboardSwitchBackImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutAutofillKeyboardSwitchBack {
    override fun invoke(switchBack: Boolean): IO<Unit> = settingsReadWriteRepository
        .setAutofillKeyboardSwitchBack(switchBack)
}
