package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals

class VaultItemPresentationPassportTest {
    @Test
    fun `the subtitle is the name then the issuing country`() {
        val text = text(
            DSecret.Passport(
                givenName = "Fixture",
                surname = "Holder",
                nationality = "Dutch",
                issuingCountry = "NL",
            ),
        )

        assertEquals("Fixture Holder, NL", text)
    }

    @Test
    fun `the subtitle skips blank parts`() {
        assertEquals("Fixture", text(DSecret.Passport(givenName = " Fixture ", surname = " ")))
        assertEquals("Holder", text(DSecret.Passport(surname = "Holder", issuingCountry = "")))
        assertEquals("NL", text(DSecret.Passport(givenName = "", issuingCountry = "NL")))
    }

    @Test
    fun `an empty passport has no subtitle`() {
        assertEquals("", text(DSecret.Passport(passportNumber = "0F1234567")))
        assertEquals("", text(null))
    }

    private fun text(
        passport: DSecret.Passport?,
    ): String = createSecret(
        id = "passport",
        type = DSecret.Type.Passport,
    )
        .copy(passport = passport)
        .toVaultItemPresentation(
            appIcons = false,
            websiteIcons = false,
        )
        .text
        .orEmpty()
}
