package com.artemchep.keyguard.common.service.crypto

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgFingerprint

/** An authentication key of a GPG key that also works as an SSH key. */
data class GpgSshKey(
    val fingerprint: String,
    val keyId: String,
    val primary: Boolean,
    val type: KeyPair.Type,
    val bitStrength: Int?,
)

/**
 * Lists the usable authentication keys that an SSH key can hold and that [gpgKey] stores the
 * private part of: the subkeys first, the newest on top, then the primary key.
 *
 * The metadata of [gpgKey] tells which private parts are stored. Without it, or for a key it
 * does not list, the private part counts as stored.
 */
fun GpgPublicKeyInfo.findAuthenticationKeysForSsh(gpgKey: DSecret.GpgKey): List<GpgSshKey> {
    if (gpgKey.privateKeyArmored.isNullOrBlank()) {
        return emptyList()
    }
    val withoutPrivatePart = gpgKey.metadata?.certificates.orEmpty()
        .flatMap { it.components }
        .filterNot { it.storedSecretMaterial }
        .mapTo(mutableSetOf()) { it.fingerprint.normalizeGpgFingerprint() }
    val subKeys = subKeys
        .sortedByDescending { it.createdAt }
        .mapNotNull { subKey ->
            GpgSshKey(
                fingerprint = subKey.fingerprint,
                keyId = subKey.keyId,
                primary = false,
                type = subKey.sshKeyType ?: return@mapNotNull null,
                bitStrength = subKey.bitStrength,
            )
        }
    val primaryKey = primarySshKeyType?.let { type ->
        GpgSshKey(
            fingerprint = fingerprint,
            keyId = keyId,
            primary = true,
            type = type,
            bitStrength = bitStrength,
        )
    }
    return (subKeys + listOfNotNull(primaryKey))
        .filterNot { it.fingerprint.normalizeGpgFingerprint() in withoutPrivatePart }
}
