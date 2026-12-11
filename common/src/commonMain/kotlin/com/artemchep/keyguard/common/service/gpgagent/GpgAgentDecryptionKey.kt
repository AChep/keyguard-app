package com.artemchep.keyguard.common.service.gpgagent

import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey

/**
 * The fingerprint to prefer for this key: the stored one, else that of its
 * first certificate's primary key. Preferring the primary lets the native
 * signer pick a signing component itself, whereas the first agent key could
 * be one that only encrypts.
 */
internal fun GpgAgentSecret.preferredGpgFingerprintOrNull(): String? = fingerprint
    ?.normalizeGpgFingerprint()
    ?.takeIf { it.isNotBlank() }
    ?: metadata.certificates.firstNotNullOfOrNull {
        it.primaryFingerprint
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
