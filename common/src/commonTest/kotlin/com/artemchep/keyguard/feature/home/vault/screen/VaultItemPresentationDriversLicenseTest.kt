package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals

class VaultItemPresentationDriversLicenseTest {
    @Test
    fun `the subtitle is the name then the issuing state`() {
        val text = text(
            DSecret.DriversLicense(
                firstName = "Jane",
                middleName = "Q",
                lastName = "Doe",
                issuingState = "CA",
            ),
        )

        assertEquals("Jane Doe, CA", text)
    }

    @Test
    fun `the subtitle skips blank parts`() {
        assertEquals("Jane", text(DSecret.DriversLicense(firstName = "Jane", lastName = " ")))
        assertEquals("Doe", text(DSecret.DriversLicense(lastName = "Doe", issuingState = "")))
        assertEquals("CA", text(DSecret.DriversLicense(firstName = "", issuingState = "CA")))
    }

    @Test
    fun `an empty license has no subtitle`() {
        assertEquals("", text(DSecret.DriversLicense(licenseNumber = "L0246813")))
        assertEquals("", text(null))
    }

    private fun text(
        driversLicense: DSecret.DriversLicense?,
    ): String = createSecret(
        id = "license",
        type = DSecret.Type.DriversLicense,
    )
        .copy(driversLicense = driversLicense)
        .toVaultItemPresentation(
            appIcons = false,
            websiteIcons = false,
        )
        .text
        .orEmpty()
}
