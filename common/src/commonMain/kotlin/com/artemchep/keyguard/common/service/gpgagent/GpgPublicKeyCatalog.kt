package com.artemchep.keyguard.common.service.gpgagent

import com.artemchep.keyguard.common.model.CipherFilterContext
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GpgAgentFilter
import com.artemchep.keyguard.common.model.filterCiphers
import com.artemchep.keyguard.common.service.agent.isEligibleForAgent
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform

/** Android also serves OpenPGP apps. Other platforms need only agent-routable keys. */
enum class GpgPublicKeyCatalog {
    AGENT,
    OPEN_PGP,
    ;

    fun secretOrNull(cipher: DSecret): GpgAgentSecret? {
        if (!cipher.isEligibleForAgent()) return null
        return when (this) {
            AGENT -> cipher.toGpgAgentSecretOrNull()
            OPEN_PGP -> cipher.toGpgOpenPgpSecretOrNull()
        }
    }

    companion object {
        internal val current: GpgPublicKeyCatalog
            get() = forPlatform(CurrentPlatform)

        internal fun forPlatform(platform: Platform): GpgPublicKeyCatalog =
            if (platform is Platform.Mobile.Android && !platform.isWatch) OPEN_PGP else AGENT
    }
}

/** Apply the same vault filter when publishing keys and attaching private material. */
suspend fun GpgAgentFilter.filterGpgCiphers(
    context: CipherFilterContext,
    ciphers: List<DSecret>,
): List<DSecret> = filterCiphers(
    context = context,
    ciphers = ciphers.filter { it.isGpgAgentSecretType() && it.isEligibleForAgent() },
)
