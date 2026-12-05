package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.flow.flow
import org.jetbrains.compose.resources.StringResource

/**
 * The bank account of [cipher]: its bank, account numbers and codes, in the
 * order Bitwarden shows them. The PIN is always concealed, the account
 * number, SWIFT code and IBAN are concealed as a card number is.
 */
internal fun RememberStateFlowScope.cipherBankAccountItems(
    context: CipherContentContext,
    cipher: DSecret,
) = flow<VaultViewItem> {
    val display = context.display
    val secrecy = context.secrecy
    val bankAccount = cipher.bankAccount ?: return@flow

    suspend fun field(
        key: String,
        value: String?,
        title: StringResource,
        verify: ((() -> Unit) -> Unit)? = null,
        visibility: Visibility = Visibility(),
        copyTitle: StringResource = Res.string.copy,
        shortcut: KeyShortcut? = null,
        monospace: Boolean = true,
    ) = value?.takeIf { it.isNotEmpty() }?.let {
        create(
            copy = context.copy,
            cryptoGenerator = context.services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("bankAccount.$key"),
            accountId = context.account.id,
            title = translate(title),
            value = it,
            shortcut = shortcut,
            verify = verify,
            visibility = visibility,
            copyTitle = copyTitle.wrap(),
            monospace = monospace,
            elevated = true,
        )
    }

    val accountType = bankAccount.accountType?.let { translate(bankAccountTypeTitle(it)) }
    val items = listOfNotNull(
        field("bankName", bankAccount.bankName, Res.string.bank_account_bank_name, monospace = false),
        field("nameOnAccount", bankAccount.nameOnAccount, Res.string.bank_account_name_on_account, monospace = false),
        field("accountType", accountType, Res.string.bank_account_type, monospace = false),
        field(
            key = "accountNumber",
            value = bankAccount.accountNumber,
            title = Res.string.bank_account_number,
            verify = secrecy.secretVerify(),
            visibility = secrecy.concealedVisibility(),
            copyTitle = Res.string.copy_account_number,
            shortcut = display.shortcut(KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true)),
        ),
        field(
            key = "routingNumber",
            value = bankAccount.routingNumber,
            title = Res.string.bank_account_routing_number,
            copyTitle = Res.string.copy_routing_number,
        ),
        field("branchNumber", bankAccount.branchNumber, Res.string.bank_account_branch_number),
        field(
            key = "pin",
            value = bankAccount.pin,
            title = Res.string.bank_account_pin,
            verify = secrecy.secretVerify(concealed = true),
            visibility = secrecy.secretVisibility(concealed = true),
            shortcut = display.shortcut(KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true, isShiftPressed = true)),
        ),
        field(
            key = "swiftCode",
            value = bankAccount.swiftCode,
            title = Res.string.bank_account_swift_code,
            verify = secrecy.secretVerify(),
            visibility = secrecy.concealedVisibility(),
        ),
        field(
            key = "iban",
            value = bankAccount.iban,
            title = Res.string.bank_account_iban,
            verify = secrecy.secretVerify(),
            visibility = secrecy.concealedVisibility(),
            copyTitle = Res.string.copy_iban,
        ),
        field("bankContactPhone", bankAccount.bankContactPhone, Res.string.bank_account_phone, monospace = false),
    )
    items.forEach { emit(it) }
}

private val bankAccountTypeTitles = mapOf(
    "checking" to Res.string.bank_account_type_checking,
    "savings" to Res.string.bank_account_type_savings,
    "certificateOfDeposit" to Res.string.bank_account_type_certificate_of_deposit,
    "lineOfCredit" to Res.string.bank_account_type_line_of_credit,
    "investmentBrokerage" to Res.string.bank_account_type_investment_brokerage,
    "moneyMarket" to Res.string.bank_account_type_money_market,
    "other" to Res.string.bank_account_type_other,
)

/**
 * The account types Bitwarden offers, as it stores them.
 */
internal val bankAccountTypes: List<String> = bankAccountTypeTitles.keys.toList()

/**
 * The title of the [accountType] of a bank account. Bitwarden stores the
 * type as free text: the types it offers get a localized title, any other
 * text shows as it is.
 */
internal fun bankAccountTypeTitle(
    accountType: String,
): TextHolder = bankAccountTypeTitles[accountType]?.wrap()
    ?: TextHolder.Value(accountType)
