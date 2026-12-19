package com.artemchep.keyguard.common.service.gpgagent

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.agent.isEligibleForAgent

/** Whether the item is a key that Keyguard's own GPG tools can work with. */
internal fun DSecret.isEligibleForGpgTools(): Boolean =
    isEligibleForAgent() && toGpgOpenPgpSecretOrNull() != null

/**
 * Maps key material for Keyguard's own OpenPGP operations, which do not need
 * the gpg-agent: a key without a keygrip, such as an RFC 9980 one, qualifies.
 * Callers are responsible for checking item eligibility.
 */
fun DSecret.toGpgOpenPgpSecretOrNull(): GpgAgentSecret? {
    val privateKeyArmored = getGpgAgentPrivateKeyArmored()
        ?.takeIf { it.isNotBlank() }
    val publicKeyArmored = getGpgAgentPublicKeyArmored()
        ?.takeIf { it.isNotBlank() }
    val metadata = parseGpgAgentMetadataOrNull()
        ?.takeIf { metadata ->
            metadata.certificates.any { it.components.isNotEmpty() }
        }
    val hasKeyMaterial = privateKeyArmored != null || publicKeyArmored != null
    if (!isGpgAgentSecretType() || !hasKeyMaterial || metadata == null) {
        return null
    }
    return GpgAgentSecret(
        cipher = this,
        privateKeyArmored = privateKeyArmored,
        publicKeyArmored = publicKeyArmored,
        fingerprint = getGpgAgentFingerprint(),
        metadata = metadata,
    )
}
