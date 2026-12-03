package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineAll

class PutAttachmentsOfflineAllImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutAttachmentsOfflineAll {
    override fun invoke(attachmentsOfflineAll: Boolean): IO<Unit> = settingsReadWriteRepository
        .setAttachmentsOfflineAll(attachmentsOfflineAll)
}
