package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.agent.isEligibleForAgent
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.gpgagent.toGpgOpenPgpSecretOrNull
import com.artemchep.keyguard.common.service.gpgagent.toGpgDecryptionKeyOrNull
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetGpgDecryptionKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first

class GetGpgDecryptionKeysImpl(
    private val getCiphers: GetCiphers,
) : GetGpgDecryptionKeys {
    override fun invoke(): IO<List<GpgOpenPgpPrivateKey>> = ioEffect(Dispatchers.Default) {
        getCiphers()
            .first()
            .asSequence()
            .filter { it.isEligibleForAgent() }
            .mapNotNull { it.toGpgOpenPgpSecretOrNull()?.toGpgDecryptionKeyOrNull() }
            // A key saved twice would be tried twice on every entry it
            // does not decrypt.
            .distinct()
            .toList()
    }
}
