package com.artemchep.keyguard.feature.home.vault.util

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.JvmTestTranslator
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.bank_account_bank_name
import com.artemchep.keyguard.res.bank_account_iban
import com.artemchep.keyguard.res.bank_account_number
import com.artemchep.keyguard.res.bank_account_phone
import com.artemchep.keyguard.res.bank_account_pin
import com.artemchep.keyguard.res.bank_account_type
import com.artemchep.keyguard.res.bank_account_type_checking
import com.artemchep.keyguard.res.date_of_birth
import com.artemchep.keyguard.res.drivers_license_class
import com.artemchep.keyguard.res.drivers_license_issuing_state
import com.artemchep.keyguard.res.expiration_date
import com.artemchep.keyguard.res.identity_first_name
import com.artemchep.keyguard.res.identity_last_name
import com.artemchep.keyguard.res.issue_date
import com.artemchep.keyguard.res.issuing_authority
import com.artemchep.keyguard.res.issuing_country
import com.artemchep.keyguard.res.license_number
import com.artemchep.keyguard.res.passport_birth_place
import com.artemchep.keyguard.res.passport_national_identification_number
import com.artemchep.keyguard.res.passport_nationality
import com.artemchep.keyguard.res.passport_number
import com.artemchep.keyguard.res.passport_sex
import com.artemchep.keyguard.res.passport_type
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.StringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CipherSendActionTest {
    @Test
    fun `sending a bank account as text offers its fields`() = runTest {
        val cipher = createSecret(
            id = "cipher-bank-account",
            type = DSecret.Type.BankAccount,
        ).copy(
            bankAccount = DSecret.BankAccount(
                bankName = "Example Bank",
                accountType = "checking",
                accountNumber = "000123456789",
                pin = "1234",
                iban = "DE89370400440532013000",
                bankContactPhone = "+1 555 0100",
            ),
        )

        val rows = sendRows(cipher)

        assertEquals(
            listOf(
                t(Res.string.bank_account_bank_name) to "Example Bank",
                t(Res.string.bank_account_type) to t(Res.string.bank_account_type_checking),
                t(Res.string.bank_account_number) to "000123456789",
                t(Res.string.bank_account_pin) to "1234",
                t(Res.string.bank_account_iban) to "DE89370400440532013000",
                t(Res.string.bank_account_phone) to "+1 555 0100",
            ),
            rows,
        )
    }

    @Test
    fun `sending a driver's license as text offers its fields`() = runTest {
        val cipher = createSecret(
            id = "cipher-drivers-license",
            type = DSecret.Type.DriversLicense,
        ).copy(
            driversLicense = DSecret.DriversLicense(
                firstName = "Jane",
                lastName = "Doe",
                dateOfBirth = "1987-04-12",
                licenseNumber = "L0246813",
                issuingState = "CA",
                expirationDate = "2031-06-30",
                licenseClass = "C",
            ),
        )

        val rows = sendRows(cipher)

        assertEquals(
            listOf(
                t(Res.string.identity_first_name) to "Jane",
                t(Res.string.identity_last_name) to "Doe",
                t(Res.string.license_number) to "L0246813",
                t(Res.string.date_of_birth) to "1987-04-12",
                t(Res.string.drivers_license_issuing_state) to "CA",
                t(Res.string.expiration_date) to "2031-06-30",
                t(Res.string.drivers_license_class) to "C",
            ),
            rows,
        )
    }

    @Test
    fun `sending a passport as text offers its fields`() = runTest {
        val cipher = createSecret(
            id = "cipher-passport",
            type = DSecret.Type.Passport,
        ).copy(
            passport = DSecret.Passport(
                surname = "Holder",
                givenName = "Fixture",
                dateOfBirth = "1988-07-09",
                sex = "X",
                birthPlace = "Fixture City",
                nationality = "Dutch",
                issuingCountry = "NL",
                passportNumber = "0F1234567",
                passportType = "P",
                nationalIdentificationNumber = "000123456",
                issuingAuthority = "Fixture Passport Office",
                issueDate = "2022-06-07",
                expirationDate = "2032-06-07",
            ),
        )

        val rows = sendRows(cipher)

        assertEquals(
            listOf(
                t(Res.string.identity_first_name) to "Fixture",
                t(Res.string.identity_last_name) to "Holder",
                t(Res.string.date_of_birth) to "1988-07-09",
                t(Res.string.passport_sex) to "X",
                t(Res.string.passport_birth_place) to "Fixture City",
                t(Res.string.passport_nationality) to "Dutch",
                t(Res.string.passport_number) to "0F1234567",
                t(Res.string.passport_type) to "P",
                t(Res.string.passport_national_identification_number) to "000123456",
                t(Res.string.issuing_country) to "NL",
                t(Res.string.issuing_authority) to "Fixture Passport Office",
                t(Res.string.issue_date) to "2022-06-07",
                t(Res.string.expiration_date) to "2032-06-07",
            ),
            rows,
        )
    }

    /** The rows that sending [cipher] as text offers, as their titles and texts. */
    private suspend fun TestScope.sendRows(
        cipher: DSecret,
    ): List<Pair<String, String?>> {
        val navigationController = RecordingNavigationController(backgroundScope)
        val scope = newVaultListTestScope(
            screenName = "cipher-send-${cipher.id}",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = navigationController,
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )

        val action = scope.cipherSendAction(
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            ciphers = listOf(cipher),
        )
        action.onClick!!.invoke()
        // Translating the names reads the string resources off the test thread.
        withContext(Dispatchers.Default) {
            withTimeout(10_000L) {
                while (navigationController.intents.isEmpty()) delay(10L)
            }
        }

        val intent = assertIs<NavigationIntent.NavigateToRoute>(navigationController.intents.single())
        val route = assertIs<RouteResultReceiver<*>>(intent.route)
        val confirmation = assertIs<ConfirmationRoute>(route.innerRoute)
        return confirmation.args.items
            .filterIsInstance<ConfirmationRoute.Args.Item.BooleanItem>()
            .map { it.title to it.text }
    }

    private suspend fun t(res: StringResource) = JvmTestTranslator.translate(res)
}
