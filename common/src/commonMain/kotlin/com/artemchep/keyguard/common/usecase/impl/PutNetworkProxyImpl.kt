package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.service.settings.VaultSettingsReadWriteRepository
import com.artemchep.keyguard.common.usecase.PutNetworkProxy

class PutNetworkProxyImpl(
    private val vaultSettingsReadWriteRepository: VaultSettingsReadWriteRepository,
) : PutNetworkProxy {
    override fun invoke(config: NetworkProxyConfig): IO<Unit> =
        vaultSettingsReadWriteRepository.setNetworkProxy(config)
}
