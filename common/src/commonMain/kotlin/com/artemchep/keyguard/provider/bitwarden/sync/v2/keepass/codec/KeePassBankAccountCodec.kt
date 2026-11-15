package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher

/**
 * Parser contract for Keyguard bank-account custom fields.
 *
 * Fields consumed or written, each named after its Bitwarden member:
 *
 * | KeePass field                  | Parser use                   |
 * |--------------------------------|------------------------------|
 * | `bankAccount_bankName`         | Bank name, plain text.       |
 * | `bankAccount_nameOnAccount`    | Name on account, plain text. |
 * | `bankAccount_accountType`      | Account type, plain text.    |
 * | `bankAccount_accountNumber`    | Account number, concealed.   |
 * | `bankAccount_routingNumber`    | Routing number, plain text.  |
 * | `bankAccount_branchNumber`     | Branch number, plain text.   |
 * | `bankAccount_pin`              | PIN, concealed.              |
 * | `bankAccount_swiftCode`        | SWIFT code, concealed.       |
 * | `bankAccount_iban`             | IBAN, concealed.             |
 * | `bankAccount_bankContactPhone` | Bank phone, plain text.      |
 *
 * Encode writes a field per non-null member, an empty one included, and
 * decode reads every field back as written, so a value keeps its leading
 * zeros and an empty value stays empty. A missing field is a `null` member.
 * The fields this codec does not read stay custom fields.
 *
 * Only the `Keyguard: Entry Type` field selects this parser, so an entry
 * that just happens to have these field names stays as it is.
 */
internal class KeePassBankAccountCodec {
    fun encode(bankAccount: BitwardenCipher.BankAccount): List<KeePassFieldWrite> = buildList {
        addPlain(KeePassFieldKey.BANK_ACCOUNT_BANK_NAME, bankAccount.bankName)
        addPlain(KeePassFieldKey.BANK_ACCOUNT_NAME_ON_ACCOUNT, bankAccount.nameOnAccount)
        addPlain(KeePassFieldKey.BANK_ACCOUNT_ACCOUNT_TYPE, bankAccount.accountType)
        addConcealed(KeePassFieldKey.BANK_ACCOUNT_ACCOUNT_NUMBER, bankAccount.accountNumber)
        addPlain(KeePassFieldKey.BANK_ACCOUNT_ROUTING_NUMBER, bankAccount.routingNumber)
        addPlain(KeePassFieldKey.BANK_ACCOUNT_BRANCH_NUMBER, bankAccount.branchNumber)
        addConcealed(KeePassFieldKey.BANK_ACCOUNT_PIN, bankAccount.pin)
        addConcealed(KeePassFieldKey.BANK_ACCOUNT_SWIFT_CODE, bankAccount.swiftCode)
        addConcealed(KeePassFieldKey.BANK_ACCOUNT_IBAN, bankAccount.iban)
        addPlain(KeePassFieldKey.BANK_ACCOUNT_BANK_CONTACT_PHONE, bankAccount.bankContactPhone)
    }

    fun decode(scope: DecodeToCipherScope): BitwardenCipher.BankAccount =
        BitwardenCipher.BankAccount(
            bankName = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_BANK_NAME),
            nameOnAccount = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_NAME_ON_ACCOUNT),
            accountType = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_ACCOUNT_TYPE),
            accountNumber = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_ACCOUNT_NUMBER),
            routingNumber = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_ROUTING_NUMBER),
            branchNumber = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_BRANCH_NUMBER),
            pin = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_PIN),
            swiftCode = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_SWIFT_CODE),
            iban = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_IBAN),
            bankContactPhone = scope.consumeFieldAndReturnContent(KeePassFieldKey.BANK_ACCOUNT_BANK_CONTACT_PHONE),
        )
}
