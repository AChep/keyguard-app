package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutAttachmentsOfflineNetwork

class PutAttachmentsOfflineNetworkImpl(
    private val settingsReadWriteRepository: SettingsReadWriteRepository,
) : PutAttachmentsOfflineNetwork {
    override fun invoke(network: AttachmentsOfflineNetwork): IO<Unit> = settingsReadWriteRepository
        .setAttachmentsOfflineNetwork(network)
}
