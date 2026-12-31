package com.artemchep.keyguard.feature.passkeys

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile

fun DSecret.Login.Fido2Credentials.formatKeyAlgorithm(): String? = formatPasskeyKeyAlgorithm(
    keyAlgorithm = keyAlgorithm,
    keyCurve = keyCurve,
)

/**
 * Adds the COSE name of a recognized key, e.g. `ES256 (ECDSA P-256)`, unless the
 * key is stored under it. Other keys keep their stored identifiers. Returns
 * `null` if both parts are blank.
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

    return PasskeyKeyProfile.fromStored(keyAlgorithm, keyCurve)
        ?.signatureAlgorithm
        ?.coseName
        ?.takeIf { it != keyAlgorithm }
        ?.let { "$it ($description)" }
        ?: description
}
