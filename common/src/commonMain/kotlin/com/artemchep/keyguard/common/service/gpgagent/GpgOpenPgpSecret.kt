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

/** Private operations available for the primary certificate exposed to OpenPGP apps. */
internal data class GpgOpenPgpKeyCapabilities(
    val primaryFingerprint: String,
    val canSign: Boolean,
    val canDecrypt: Boolean,
)

/**
 * A subkey may belong to several certificates. Only an exact primary
 * fingerprint (or a single certificate when none was stored) selects a ring.
 */
private fun GpgAgentSecret.openPgpCertificateOrNull(): GpgAgentCertificateMetadata? {
    val selector = fingerprint?.takeIf(String::isNotBlank)?.normalizeGpgFingerprint()
    return metadata.certificates.singleOrNull {
        selector == null || it.primaryFingerprint.normalizeGpgFingerprint() == selector
    }?.takeIf { it.primaryFingerprint.normalizeGpgFingerprint().isNotEmpty() }
}

/** Match the stored index to a catalog ring whose operation was already authorized. */
fun GpgAgentSecret.openPgpPrivateKeyArmoredOrNull(primaryFingerprint: String): String? {
    val certificate = openPgpCertificateOrNull() ?: return null
    return privateKeyArmored?.takeIf { armored ->
        armored.isNotBlank() &&
            certificate.primaryFingerprint.normalizeGpgFingerprint() == primaryFingerprint.normalizeGpgFingerprint() &&
            certificate.components.any { it.storedSecretMaterial }
    }
}

/** Catalog sync evaluates policy once. Without a current evaluation only public discovery is available. */
internal fun GpgAgentSecret.openPgpCapabilities(): GpgOpenPgpKeyCapabilities? {
    val certificate = openPgpCertificateOrNull() ?: return null
    val policy = authorization?.takeIf { it.isSupported && hasPrivateKey }
    fun hasAuthorizedComponent(fingerprints: Set<String>): Boolean =
        certificate.components.any { component ->
            component.storedSecretMaterial && component.fingerprint.normalizeGpgFingerprint() in fingerprints
        }

    return GpgOpenPgpKeyCapabilities(
        primaryFingerprint = certificate.primaryFingerprint.normalizeGpgFingerprint(),
        canSign = policy != null && hasAuthorizedComponent(policy.signingFingerprints),
        canDecrypt = policy != null && hasAuthorizedComponent(policy.decryptionFingerprints),
    )
}
