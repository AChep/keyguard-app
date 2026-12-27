package com.artemchep.keyguard.common.service.gpgagent

/**
 * Whether [privateKeyArmored] can sign changes to its own certificate, such as a new expiry or
 * User ID. That takes the secret of the primary key. A key that [metadata] doesn't describe
 * counts as able to: the native code has the final say.
 */
fun canEditGpgCertificate(
    privateKeyArmored: String?,
    fingerprint: String?,
    metadata: GpgAgentKeyMetadata?,
): Boolean {
    if (privateKeyArmored.isNullOrBlank()) return false
    val primaryFingerprint = fingerprint.orEmpty().normalizeGpgFingerprint()
    val certificate = metadata?.certificates?.firstOrNull {
        it.components.isNotEmpty() && it.primaryFingerprint.normalizeGpgFingerprint() == primaryFingerprint
    }
    return certificate?.hasStoredPrimarySecret ?: true
}
