package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.service.settings.VaultSettingsReadRepository
import com.artemchep.keyguard.common.usecase.GetNetworkProxy
import kotlinx.coroutines.flow.distinctUntilChanged

class GetNetworkProxyImpl(
    vaultSettingsReadRepository: VaultSettingsReadRepository,
) : GetNetworkProxy {
    private val sharedFlow = vaultSettingsReadRepository.getNetworkProxy()
        .distinctUntilChanged()

    override fun invoke() = sharedFlow
}
