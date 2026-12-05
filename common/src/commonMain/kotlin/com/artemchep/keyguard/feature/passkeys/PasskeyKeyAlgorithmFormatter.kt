package com.artemchep.keyguard.feature.passkeys

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import com.artemchep.keyguard.util.webauthn.crypto.PasskeySignatureAlgorithm

fun DSecret.Login.Fido2Credentials.formatKeyAlgorithm(): String? = formatPasskeyKeyAlgorithm(
    keyAlgorithm = keyAlgorithm,
    keyCurve = keyCurve,
)

/**
 * Formats a stored passkey key for display, e.g. `ES256 (ECDSA P-256)` for a
 * key profile Keyguard can sign with, or the stored parts as they are
 * otherwise. Returns `null` if both parts are blank. Not localized: these are
 * technical identifiers.
 *
 * The profile match is exact, like the signer's own check, so the COSE name
 * only appears for keys Keyguard actually signs with.
 */
fun formatPasskeyKeyAlgorithm(
    keyAlgorithm: String,
    keyCurve: String,
): String? {
    val description = listOf(keyAlgorithm, keyCurve)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(separator = " ")
        .takeIf { it.isNotEmpty() }
        ?: return null

    val profile = PasskeyKeyProfile.entries
        .firstOrNull { it.keyAlgorithm == keyAlgorithm && it.keyCurve == keyCurve }
    return profile
        ?.let { "${it.signatureAlgorithm.name} ($description)" }
        ?: description
}

private val PasskeyKeyProfile.signatureAlgorithm: PasskeySignatureAlgorithm
    get() = when (this) {
        PasskeyKeyProfile.EC_P256 -> PasskeySignatureAlgorithm.ES256
    }
