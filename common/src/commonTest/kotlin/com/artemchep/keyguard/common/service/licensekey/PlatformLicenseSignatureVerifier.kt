package com.artemchep.keyguard.common.service.licensekey

/** The JVM and Apple targets each declare their own [LicenseSignatureVerifier]. */
internal expect fun platformLicenseSignatureVerifier(): LicenseSignatureVerifier
