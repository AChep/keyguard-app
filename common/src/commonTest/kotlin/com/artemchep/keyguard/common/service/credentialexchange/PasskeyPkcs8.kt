package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeSshKeyType
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile

/**
 * A new private key of [profile] as PKCS#8. Keyguard creates no Ed25519 and RSA
 * passkeys, so those are SSH keys, which export in the same form. The caller
 * clears it.
 */
internal fun passkeyPkcs8(profile: PasskeyKeyProfile): ByteArray = when (profile) {
    PasskeyKeyProfile.ED25519 -> sshPkcs8(NativeSshKeyType.ED25519)

    PasskeyKeyProfile.RSA -> sshPkcs8(NativeSshKeyType.RSA, rsaBits = 2048)

    PasskeyKeyProfile.EC_P256,
    PasskeyKeyProfile.EC_P384,
    PasskeyKeyProfile.EC_P521,
    PasskeyKeyProfile.ML_DSA_44,
    PasskeyKeyProfile.ML_DSA_65,
    PasskeyKeyProfile.ML_DSA_87,
    -> NativePasskeyCrypto.generate(profile.signatureAlgorithm).privateKeyPkcs8
}

private fun sshPkcs8(
    type: NativeSshKeyType,
    rsaBits: Int? = null,
): ByteArray {
    val key = NativeCrypto.ssh.generate(type, rsaBits)
    val text = NativeCrypto.ssh.describe(type, key.privateKey, key.publicKey)
    return NativeCrypto.ssh.exportCxf(text.privateKeyPem, text.publicKeyOpenSsh).privateKeyPkcs8
}
