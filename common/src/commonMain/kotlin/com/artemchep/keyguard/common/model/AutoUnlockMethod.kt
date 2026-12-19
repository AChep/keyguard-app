package com.artemchep.keyguard.common.model

/** Device-local preference. The default uses biometrics when enrolled and available. */
enum class AutoUnlockMethod(val key: String) {
    None("none"),
    Biometric("biometric"),
    YubiKey("yubikey"),
    Fido2("fido2");

    val isSecurityKey: Boolean get() = this == YubiKey || this == Fido2
}

data class AutoUnlockSettings(
    val method: AutoUnlockMethod = AutoUnlockMethod.Biometric,
    val biometricFallback: Boolean = true,
) {
    fun resolve(methods: UnlockMethods): UnlockAvailability {
        val selected = when {
            method in methods.available -> method
            method.isSecurityKey && biometricFallback && methods.biometric.available -> AutoUnlockMethod.Biometric
            else -> AutoUnlockMethod.None
        }
        return UnlockAvailability(
            methods = methods,
            selected = selected,
            biometricFallback = biometricFallback.takeIf { selected.isSecurityKey && methods.biometric.available },
        )
    }
}
