package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutCheckPinPasswords

class PutCheckPinPasswordsImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutCheckPinPasswords {
    override fun invoke(checkPinPasswords: Boolean): IO<Unit> = settingsReadWriteRepository
        .setCheckPinPasswords(checkPinPasswords)
}
