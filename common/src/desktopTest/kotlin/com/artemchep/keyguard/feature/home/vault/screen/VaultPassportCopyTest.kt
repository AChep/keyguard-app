package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.home.vault.quicksearch.createSecret
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy_passport_number
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The copies a passport offers, see [VaultRePromptTest] for the other
 * types.
 */
class VaultPassportCopyTest {
    private val passport = DSecret.Passport(
        givenName = "Fixture",
        surname = "Holder",
        passportNumber = "0F1234567",
        nationalIdentificationNumber = "000123456",
        issuingCountry = "NL",
    )

    @Test
    fun `primary copy of a passport number is a secret`() {
        val secret = createSecret(
            type = DSecret.Type.Passport,
        ).copy(passport = passport)

        val copy = vaultViewPrimaryCopy(secret)

        assertEquals(
            VaultViewPrimaryCopy(
                value = "0F1234567",
                type = CopyText.Type.PASSPORT_NUMBER,
                secret = true,
            ),
            copy,
        )
    }

    @Test
    fun `list actions of a passport offer to copy the passport number`() = runTest {
        val secret = createSecret(
            type = DSecret.Type.Passport,
        ).copy(passport = passport)

        val titles = listActionTitles(secret)

        assertEquals(
            listOf(
                Res.string.copy_passport_number.wrap(),
            ),
            titles,
        )
    }

    @Test
    fun `list actions of a re-prompt passport do not offer to copy secrets`() = runTest {
        val secret = createSecret(
            type = DSecret.Type.Passport,
        ).copy(
            passport = passport,
            reprompt = true,
        )

        val titles = listActionTitles(secret)

        assertEquals(emptyList(), titles)
    }
}
