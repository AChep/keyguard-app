package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.apple.JvmTestTranslator
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.bank_account_type_checking
import com.artemchep.keyguard.res.copy_account_number
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CipherBankAccountItemsTest {
    private val bankAccount = DSecret.BankAccount(
        bankName = "Example Bank",
        nameOnAccount = "Jane Doe",
        accountType = "checking",
        accountNumber = "000123456789",
        routingNumber = "021000021",
        branchNumber = "0042",
        pin = "1234",
        swiftCode = "EXAMPLEXXX",
        iban = "DE89370400440532013000",
        bankContactPhone = "+1 555 0100",
    )

    @Test
    fun `all fields of a bank account show in order`() = runTest {
        val items = items(bankAccount, concealFields = false)

        assertEquals(
            listOf(
                "bankAccount.bankName",
                "bankAccount.nameOnAccount",
                "bankAccount.accountType",
                "bankAccount.accountNumber",
                "bankAccount.routingNumber",
                "bankAccount.branchNumber",
                "bankAccount.pin",
                "bankAccount.swiftCode",
                "bankAccount.iban",
                "bankAccount.bankContactPhone",
            ),
            items.map { it.id },
        )
        val values = items.filterIsInstance<VaultViewItem.Value>().associate { it.id to it.value }
        assertEquals("Example Bank", values["bankAccount.bankName"])
        assertEquals("000123456789", values["bankAccount.accountNumber"])
        assertEquals("+1 555 0100", values["bankAccount.bankContactPhone"])
    }

    @Test
    fun `the PIN is concealed even if fields are not concealed`() = runTest {
        val values = values(bankAccount, concealFields = false)

        assertTrue(values.getValue("bankAccount.pin").visibility.concealed)
    }

    @Test
    fun `the account number SWIFT code and IBAN follow the conceal fields option`() = runTest {
        val revealed = values(bankAccount, concealFields = false)
        val concealed = values(bankAccount, concealFields = true)

        listOf(
            "bankAccount.accountNumber",
            "bankAccount.swiftCode",
            "bankAccount.iban",
        ).forEach { id ->
            assertFalse(revealed.getValue(id).visibility.concealed, id)
            assertTrue(concealed.getValue(id).visibility.concealed, id)
        }
        listOf(
            "bankAccount.bankName",
            "bankAccount.nameOnAccount",
            "bankAccount.routingNumber",
            "bankAccount.branchNumber",
            "bankAccount.bankContactPhone",
        ).forEach { id ->
            assertFalse(concealed.getValue(id).visibility.concealed, id)
        }
    }

    @Test
    fun `a known account type shows its title and another one shows as is`() = runTest {
        val known = values(bankAccount, concealFields = false)
        val unknown = values(bankAccount.copy(accountType = "Joint account"), concealFields = false)

        assertEquals(
            JvmTestTranslator.translate(Res.string.bank_account_type_checking),
            known.getValue("bankAccount.accountType").value,
        )
        assertEquals("Joint account", unknown.getValue("bankAccount.accountType").value)
    }

    @Test
    fun `an empty bank account shows nothing`() = runTest {
        val blank = DSecret.BankAccount(
            bankName = "",
            nameOnAccount = "",
            accountType = "",
            accountNumber = "",
            routingNumber = "",
            branchNumber = "",
            pin = "",
            swiftCode = "",
            iban = "",
            bankContactPhone = "",
        )
        assertEquals(emptyList(), items(blank, concealFields = false))
        assertEquals(emptyList(), items(DSecret.BankAccount(), concealFields = false))
        assertEquals(emptyList(), items(null, concealFields = false))
    }

    @Test
    fun `a concealed account number asks to confirm the access before it is copied`() = runTest {
        val clipboard = RecordingClipboardService()
        var verifications = 0
        val values = values(
            bankAccount = bankAccount,
            concealFields = true,
            clipboard = clipboard,
            verify = { verifications += 1 },
        )

        val copyAction = values.getValue("bankAccount.accountNumber").dropdown
            .filterIsInstance<FlatItemAction>()
            .single { it.title == Res.string.copy_account_number.wrap() }
        copyAction.onClick!!.invoke()

        assertEquals(1, verifications)
        assertTrue(clipboard.clips.isEmpty())
    }

    private suspend fun TestScope.values(
        bankAccount: DSecret.BankAccount?,
        concealFields: Boolean,
        clipboard: RecordingClipboardService = RecordingClipboardService(),
        verify: ((() -> Unit) -> Unit)? = null,
    ) = items(
        bankAccount = bankAccount,
        concealFields = concealFields,
        clipboard = clipboard,
        verify = verify,
    )
        .filterIsInstance<VaultViewItem.Value>()
        .associateBy { it.id }

    private suspend fun TestScope.items(
        bankAccount: DSecret.BankAccount?,
        concealFields: Boolean,
        clipboard: RecordingClipboardService = RecordingClipboardService(),
        verify: ((() -> Unit) -> Unit)? = null,
    ): List<VaultViewItem> = testCipherContentItems(
        cipher = createSecret(
            id = "cipher-bank-account",
            type = DSecret.Type.BankAccount,
        ).copy(bankAccount = bankAccount),
        secrecy = CipherContentSecrecy(
            concealFields = concealFields,
            verify = verify,
        ),
        clipboard = clipboard,
        items = RememberStateFlowScope::cipherBankAccountItems,
    )
}
