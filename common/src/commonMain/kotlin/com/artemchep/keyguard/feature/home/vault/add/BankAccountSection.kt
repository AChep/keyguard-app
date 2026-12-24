package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.accountNumber
import com.artemchep.keyguard.common.model.create.accountType
import com.artemchep.keyguard.common.model.create.bankAccount
import com.artemchep.keyguard.common.model.create.bankContactPhone
import com.artemchep.keyguard.common.model.create.bankName
import com.artemchep.keyguard.common.model.create.branchNumber
import com.artemchep.keyguard.common.model.create.iban
import com.artemchep.keyguard.common.model.create.nameOnAccount
import com.artemchep.keyguard.common.model.create.pin
import com.artemchep.keyguard.common.model.create.routingNumber
import com.artemchep.keyguard.common.model.create.swiftCode
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.editor.buildEditorActions
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.section
import com.artemchep.keyguard.feature.home.vault.screen.content.bankAccountTypeTitle
import com.artemchep.keyguard.feature.home.vault.screen.content.bankAccountTypes
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map

internal val bankAccountFields = listOf(
    VaultFieldSpec(
        "bankAccount.bankName",
        Res.string.bank_account_bank_name,
        CreateRequest.bankAccount.bankName,
    ) { it.bankAccount?.bankName },
    VaultFieldSpec(
        "bankAccount.nameOnAccount",
        Res.string.bank_account_name_on_account,
        CreateRequest.bankAccount.nameOnAccount,
    ) { it.bankAccount?.nameOnAccount },
    VaultFieldSpec(
        "bankAccount.accountType",
        Res.string.bank_account_type,
        CreateRequest.bankAccount.accountType,
        VaultFieldSpec.Kind.AccountType,
    ) { it.bankAccount?.accountType },
    VaultFieldSpec(
        "bankAccount.accountNumber",
        Res.string.bank_account_number,
        CreateRequest.bankAccount.accountNumber,
        VaultFieldSpec.Kind.Digits,
    ) { it.bankAccount?.accountNumber },
    VaultFieldSpec(
        "bankAccount.routingNumber",
        Res.string.bank_account_routing_number,
        CreateRequest.bankAccount.routingNumber,
        VaultFieldSpec.Kind.Digits,
    ) { it.bankAccount?.routingNumber },
    VaultFieldSpec(
        "bankAccount.branchNumber",
        Res.string.bank_account_branch_number,
        CreateRequest.bankAccount.branchNumber,
        VaultFieldSpec.Kind.Digits,
    ) { it.bankAccount?.branchNumber },
    VaultFieldSpec(
        "bankAccount.pin",
        Res.string.bank_account_pin,
        CreateRequest.bankAccount.pin,
        VaultFieldSpec.Kind.Digits,
    ) { it.bankAccount?.pin },
    VaultFieldSpec(
        "bankAccount.swiftCode",
        Res.string.bank_account_swift_code,
        CreateRequest.bankAccount.swiftCode,
        VaultFieldSpec.Kind.Code,
    ) { it.bankAccount?.swiftCode },
    VaultFieldSpec(
        "bankAccount.iban",
        Res.string.bank_account_iban,
        CreateRequest.bankAccount.iban,
        VaultFieldSpec.Kind.Code,
    ) { it.bankAccount?.iban },
    VaultFieldSpec(
        "bankAccount.bankContactPhone",
        Res.string.bank_account_phone,
        CreateRequest.bankAccount.bankContactPhone,
        VaultFieldSpec.Kind.Phone,
    ) { it.bankAccount?.bankContactPhone },
)

internal suspend fun RememberStateFlowScope.produceBankAccountSection(
    form: VaultForm,
    args: AddRoute.Args,
): List<EditorItem> = bankAccountFields.flatMap { field ->
    if (field.kind == VaultFieldSpec.Kind.AccountType) {
        listOf(accountTypeItem(form, field))
    } else {
        textItems(form, args, field)
    }
}

private suspend fun RememberStateFlowScope.accountTypeItem(
    form: VaultForm,
    field: VaultFieldSpec,
): EditorItem.Enum {
    val id = field.id
    val handle = form.controls[field.input]
    // Keep an incoming custom type available when the user tries a standard option.
    var customType = handle.sink.value.text
    val toState: suspend (TextCell) -> EditorItem.Enum.State = { cell ->
        val value = cell.text
        if (value.isNotBlank() && value !in bankAccountTypes) customType = value
        val options = buildList {
            add("")
            addAll(bankAccountTypes)
            if (customType.isNotBlank() && customType !in bankAccountTypes) add(customType)
        }
        val select = handle.editAt(cell.revision)
        val dropdown = buildEditorActions {
            section {
                this += options.map { option ->
                    EditorAction(
                        id = "$id.$option",
                        title = translate(
                            option.takeIf { it.isNotBlank() }
                                ?.let(::bankAccountTypeTitle)
                                ?: Res.string.none.wrap(),
                        ),
                        selected = option == value,
                        onClick = { select(option) },
                    )
                }
            }
        }
        EditorItem.Enum.State(
            data = value,
            value = value
                .takeIf { it.isNotBlank() }
                ?.let { translate(bankAccountTypeTitle(it)) }
                .orEmpty(),
            dropdown = dropdown,
        )
    }
    val state = handle.sink.map(toState)
        .persistingStateIn(
            scope = screenScope,
            started = SharingStarted.WhileSubscribed(),
            initialValue = toState(handle.sink.value),
        )
    return EditorItem.Enum(
        id = id,
        label = translate(field.label),
        state = state,
    )
}
