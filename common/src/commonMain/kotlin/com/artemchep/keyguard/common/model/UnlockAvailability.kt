package com.artemchep.keyguard.common.model

/** Enrollment survives temporary loss of platform support. */
data class UnlockMethodStatus(
    val supported: Boolean,
    val enrolled: Boolean,
) {
    val available: Boolean get() = supported && enrolled
}

data class UnlockMethods(
    val biometric: UnlockMethodStatus,
    val yubiKey: UnlockMethodStatus,
    val fido2: UnlockMethodStatus,
) {
    val available = buildList {
        if (biometric.available) add(AutoUnlockMethod.Biometric)
        if (yubiKey.available) add(AutoUnlockMethod.YubiKey)
        if (fido2.available) add(AutoUnlockMethod.Fido2)
    }
}

data class UnlockAvailability(
    val methods: UnlockMethods,
    val selected: AutoUnlockMethod,
    /** Null when a biometric fallback cannot be offered. */
    val biometricFallback: Boolean?,
)
