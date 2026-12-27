package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class KeePassBankAccountCodecTest {
    private val codec = KeePassBankAccountCodec()

    @Test
    fun `encode-decode preserves every member and its leading zeros`() {
        val (decoded, scope) = roundTrip(bankAccount())

        assertEquals(bankAccount(), decoded)
        assertTrue(scope.getAvailableFields().isEmpty())
    }

    @Test
    fun `encode conceals the account number PIN SWIFT code and IBAN`() {
        val writes = codec.encode(bankAccount())
            .associate { it.key to it.value }

        assertEquals(
            setOf(
                KeePassFieldKey.BANK_ACCOUNT_ACCOUNT_NUMBER,
                KeePassFieldKey.BANK_ACCOUNT_PIN,
                KeePassFieldKey.BANK_ACCOUNT_SWIFT_CODE,
                KeePassFieldKey.BANK_ACCOUNT_IBAN,
            ),
            writes.filterValues { it is EntryValue.Encrypted }.keys,
        )
        assertEquals(10, writes.size)
        assertEquals(
            listOf(
                "bankAccount_bankName",
                "bankAccount_nameOnAccount",
                "bankAccount_accountType",
                "bankAccount_accountNumber",
                "bankAccount_routingNumber",
                "bankAccount_branchNumber",
                "bankAccount_pin",
                "bankAccount_swiftCode",
                "bankAccount_iban",
                "bankAccount_bankContactPhone",
            ),
            writes.keys.toList(),
        )
    }

    private fun roundTrip(
        bankAccount: BitwardenCipher.BankAccount,
    ): Pair<BitwardenCipher.BankAccount, DecodeToCipherScope> {
        val writes = codec.encode(bankAccount)
        val entry = Entry(
            uuid = Uuid.parse("00000000-0000-0000-0000-000000000001"),
            fields = EntryFields.of(*writes.map { it.key to it.value }.toTypedArray()),
        )
        val scope = DecodeToCipherScope(entry)
        return codec.decode(scope) to scope
    }

    private fun bankAccount() = BitwardenCipher.BankAccount(
        bankName = "Bank",
        nameOnAccount = "Alice",
        accountType = "Checking",
        accountNumber = "000123",
        routingNumber = "021000021",
        branchNumber = "007",
        pin = "0042",
        swiftCode = "BANKUS33",
        iban = "DE89370400440532013000",
        bankContactPhone = "+1 555 0100",
    )
}
