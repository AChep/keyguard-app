package com.artemchep.keyguard.test

import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.crypto.GpgPublicSubKeyInfo
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadata
import kotlin.time.Instant

fun generatedGpgKey(
    privateKey: String = "PRIVATE",
    publicKey: String = "PUBLIC",
    fingerprint: String = "FINGERPRINT",
    metadata: GpgAgentKeyMetadata? = GpgAgentKeyMetadata(),
    userId: String = "Keyguard Test <test@example.com>",
    typeLabel: String = "OpenPGP",
): GeneratedGpgKey = GeneratedGpgKey(
    privateKeyArmored = privateKey,
    publicKeyArmored = publicKey,
    fingerprint = fingerprint,
    metadata = metadata,
    userId = userId,
    typeLabel = typeLabel,
)

/** A parsed Ed25519 key that has only its [subKeys]. */
fun gpgPublicKeyInfo(
    fingerprint: String,
    subKeys: List<GpgPublicSubKeyInfo>,
    primarySshKeyType: KeyPair.Type? = null,
) = GpgPublicKeyInfo(
    fingerprint = fingerprint,
    keyId = fingerprint.takeLast(16),
    algorithm = "EDDSA",
    bitStrength = 256,
    userIds = emptyList(),
    emails = emptyList(),
    createdAt = Instant.fromEpochSeconds(0L),
    expiresAt = null,
    revoked = false,
    canSign = false,
    canEncrypt = false,
    publicKeyArmored = "public",
    subKeys = subKeys,
    primaryCanAuthenticate = primarySshKeyType != null,
    primarySshKeyType = primarySshKeyType,
)

/** A parsed subkey that can authenticate if it has an [sshKeyType]. */
fun gpgPublicSubKeyInfo(
    fingerprint: String,
    createdAt: Long = 0L,
    sshKeyType: KeyPair.Type? = KeyPair.Type.ED25519,
) = GpgPublicSubKeyInfo(
    fingerprint = fingerprint,
    keyId = fingerprint.takeLast(16),
    algorithm = "EDDSA",
    canSign = false,
    canEncrypt = false,
    revoked = false,
    createdAt = Instant.fromEpochSeconds(createdAt),
    expiresAt = null,
    canAuthenticate = sshKeyType != null,
    sshKeyType = sshKeyType,
)
