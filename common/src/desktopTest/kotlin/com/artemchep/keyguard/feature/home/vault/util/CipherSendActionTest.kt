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
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
        val navigationController = RecordingNavigationController(backgroundScope)
        val scope = newVaultListTestScope(
            screenName = "cipher-send-bank-account",
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = InMemoryScreenStateStore(),
            navigationController = navigationController,
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )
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
        val rows = confirmation.args.items
            .filterIsInstance<ConfirmationRoute.Args.Item.BooleanItem>()
            .map { it.title to it.text }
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

    private suspend fun t(res: StringResource) = JvmTestTranslator.translate(res)
}
