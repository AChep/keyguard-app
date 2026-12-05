package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineMaxSize

class PutAttachmentsOfflineMaxSizeImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutAttachmentsOfflineMaxSize {
    override fun invoke(maxSize: Long): IO<Unit> = settingsReadWriteRepository
        .setAttachmentsOfflineMaxSize(maxSize)
}
