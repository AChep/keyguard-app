package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.brand
import com.artemchep.keyguard.common.model.create.card
import com.artemchep.keyguard.common.model.create.cardholderName
import com.artemchep.keyguard.common.model.create.code
import com.artemchep.keyguard.common.model.create.expMonth
import com.artemchep.keyguard.common.model.create.expYear
import com.artemchep.keyguard.common.model.create.number
import com.artemchep.keyguard.common.model.creditCards
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.common.util.validLuhn
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.datepicker.DatePickerResult
import com.artemchep.keyguard.feature.datepicker.DatePickerRoute
import com.artemchep.keyguard.feature.editor.FieldRule
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.res.*
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine

private val number = VaultFieldSpec(
    "card.number",
    Res.string.card_number,
    CreateRequest.card.number,
    VaultFieldSpec.Kind.CardNumber,
    rules = listOf(
        FieldRule(Res.string.error_invalid_card_number, ValidationIssue.Severity.Warning) { !validCardNumber(it) },
    ),
) { it.card?.number }
private val brand = VaultFieldSpec(
    "card.brand",
    Res.string.card_type,
    CreateRequest.card.brand,
) { it.card?.brand }
private val code = VaultFieldSpec(
    "card.code",
    Res.string.card_cvv,
    CreateRequest.card.code,
    VaultFieldSpec.Kind.Digits,
) { it.card?.code }
private val expiryMonth = VaultFieldSpec(
    "card.exp.month",
    Res.string.card_expiry_month,
    CreateRequest.card.expMonth,
    controlId = "card.exp",
) { it.card?.expMonth }
private val expiryYear = VaultFieldSpec(
    "card.exp.year",
    Res.string.card_expiry_year,
    CreateRequest.card.expYear,
    controlId = "card.exp",
) { it.card?.expYear }
private val holder = VaultFieldSpec(
    "card.cardholderName",
    Res.string.cardholder_name,
    CreateRequest.card.cardholderName,
) { it.card?.cardholderName }

internal val cardFields = listOf(number, brand, code, expiryMonth, expiryYear, holder)

internal suspend fun RememberStateFlowScope.produceCardSection(
    form: VaultForm,
    args: AddRoute.Args,
): List<EditorItem> = buildList {
    val brands = creditCards.map { it.name }.toPersistentList()
    addAll(
        textItems(
            form,
            args,
            number,
            hint = "4111 1111 1111 1111",
        ),
    )
    addAll(textItems(form, args, brand, hint = brands.firstOrNull(), options = brands))
    addAll(textItems(form, args, code, hint = "111"))
    add(expiryItem(form))
    addAll(textItems(form, args, holder))
}

private fun validCardNumber(value: String): Boolean {
    val digits = value.filter { it in '0'..'9' }
    if (digits.isEmpty()) return true
    val luhn by lazy { validLuhn(digits) }
    return creditCards.any { type ->
        when {
            !type.eagerPattern.containsMatchIn(digits) -> false
            digits.length < type.digits.first -> true
            digits.length !in type.digits -> false
            else -> type.pattern.matches(digits) && (!type.luhn || luhn)
        }
    }
}

private fun TextFieldHandle.model(cell: TextCell) = TextFieldModel(
    id = id,
    text = cell.text,
    textRevision = cell.revision,
    onChange = editAt(cell.revision),
    onSetText = ::setText,
)

private suspend fun RememberStateFlowScope.expiryItem(form: VaultForm): EditorItem.DateMonthYear {
    val month = form.controls[expiryMonth.input]
    val year = form.controls[expiryYear.input]

    fun state(
        m: TextCell,
        y: TextCell,
    ) = EditorItem.DateMonthYear.State(
        month = month.model(m),
        year = year.model(y),
        onClick = {
            val route = registerRouteResultReceiver(
                DatePickerRoute(DatePickerRoute.Args(month = m.text.toIntOrNull(), year = y.text.toIntOrNull())),
            ) { result ->
                // A sync can update either control while the picker covers the form.
                if (result is DatePickerResult.Confirm && month.sink.value == m && year.sink.value == y) {
                    val (monthValue, yearValue) = result.toMonthAndYearStrings()
                    month.setText(monthValue)
                    year.setText(yearValue)
                }
            }
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
    val flow = combine(month.sink, year.sink, ::state).persistingStateIn(
        scope = screenScope,
        started = SharingStarted.WhileSubscribed(),
        initialValue = state(month.sink.value, year.sink.value),
    )
    return EditorItem.DateMonthYear(
        id = expiryMonth.controlId,
        label = translate(Res.string.expiry_date),
        state = flow,
    )
}
