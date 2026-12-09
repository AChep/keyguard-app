package com.artemchep.keyguard.common.service.gpgagent

import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey

/**
 * The fingerprint to prefer for this key: the stored one, or else that of
 * its first usable agent key.
 */
internal fun GpgAgentSecret.preferredGpgFingerprintOrNull(): String? = fingerprint
    ?.normalizeGpgFingerprint()
    ?.takeIf { it.isNotBlank() }
    ?: metadata.routableAgentKeys
        .filter { it.isUsableAgentKey }
        .firstNotNullOfOrNull {
            it.fingerprint
                .normalizeGpgFingerprint()
                .takeIf(String::isNotBlank)
        }

/**
 * The private key to decrypt messages with, or `null` without one.
 * Decryption matches recipients against the private key packets, so the
 * narrower agent capabilities and the current authorization do not limit it.
 */
internal fun GpgAgentSecret.toGpgDecryptionKeyOrNull(): GpgOpenPgpPrivateKey? = privateKeyArmored
    ?.takeIf { it.isNotBlank() }
    ?.let { armored ->
        GpgOpenPgpPrivateKey(
            armored = armored,
            preferredFingerprint = preferredGpgFingerprintOrNull(),
        )
    }
