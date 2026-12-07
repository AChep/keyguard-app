package com.artemchep.keyguard.common.service.sshagent

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.agent.isEligibleForAgent
import com.artemchep.keyguard.nativecrypto.NativeCryptoSsh

fun DSecret.isEligibleForSshAgent(): Boolean =
    type == DSecret.Type.SshKey && isEligibleForAgent() &&
        !sshKey?.privateKey.isNullOrBlank() &&
        isSupportedSshAgentKeyType(sshKey?.publicKey?.let(::extractSshKeyType))

internal fun SshAgentPublicKeyRow.isEligibleForSshAgent(): Boolean =
    canSign && isSupportedSshAgentKeyType(keyType)

private fun isSupportedSshAgentKeyType(keyType: String?): Boolean =
    keyType == NativeCryptoSsh.ALGORITHM_SSH_ED25519 ||
        keyType == NativeCryptoSsh.ALGORITHM_SSH_RSA ||
        keyType == NativeCryptoSsh.ALGORITHM_SSH_MLDSA44_ED25519
