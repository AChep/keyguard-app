package com.artemchep.keyguard.common.service.licensekey

internal actual fun platformLicenseSignatureVerifier(): LicenseSignatureVerifier = EcdsaP256LicenseSignatureVerifier()
