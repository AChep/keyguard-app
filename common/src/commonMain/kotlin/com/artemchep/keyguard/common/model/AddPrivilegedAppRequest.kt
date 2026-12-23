package com.artemchep.keyguard.common.model

data class AddPrivilegedAppRequest(
    val packageName: String,
    /** Several, if the app is signed by several signers. */
    val certFingerprintsSha256: List<String>,
) {
    /** The certificates of this app that are not in the [apps]. */
    fun missingCertFingerprints(apps: List<DPrivilegedApp>): List<String> {
        val existingCertFingerprints = apps
            .filter { app -> app.packageName == packageName }
            .map { app -> app.certFingerprintSha256 }
        return certFingerprintsSha256 - existingCertFingerprints
    }
}
