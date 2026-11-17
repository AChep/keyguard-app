package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.home.vault.quicksearch.createSecret
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy_license_number
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The copies a driver's license offers, see [VaultRePromptTest] for the
 * other types.
 */
class VaultDriversLicenseCopyTest {
    private val driversLicense = DSecret.DriversLicense(
        firstName = "Jane",
        lastName = "Doe",
        licenseNumber = "L0246813",
        issuingState = "CA",
    )

    @Test
    fun `primary copy of a driver's license number is a secret`() {
        val secret = createSecret(
            type = DSecret.Type.DriversLicense,
        ).copy(driversLicense = driversLicense)

        val copy = vaultViewPrimaryCopy(secret)

        assertEquals(
            VaultViewPrimaryCopy(
                value = "L0246813",
                type = CopyText.Type.LICENSE_NUMBER,
                secret = true,
            ),
            copy,
        )
    }

    @Test
    fun `list actions of a driver's license offer to copy the license number`() = runTest {
        val secret = createSecret(
            type = DSecret.Type.DriversLicense,
        ).copy(driversLicense = driversLicense)

        val titles = listActionTitles(secret)

        assertEquals(
            listOf(
                Res.string.copy_license_number.wrap(),
            ),
            titles,
        )
    }

    @Test
    fun `list actions of a re-prompt driver's license do not offer to copy secrets`() = runTest {
        val secret = createSecret(
            type = DSecret.Type.DriversLicense,
        ).copy(
            driversLicense = driversLicense,
            reprompt = true,
        )

        val titles = listActionTitles(secret)

        assertEquals(emptyList(), titles)
    }
}
