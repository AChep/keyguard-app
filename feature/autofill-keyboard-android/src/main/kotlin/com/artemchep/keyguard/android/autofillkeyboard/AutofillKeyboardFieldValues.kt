package com.artemchep.keyguard.android.autofillkeyboard

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardField
import com.artemchep.keyguard.feature.autofillkeyboard.FieldDescriptorKind
import com.artemchep.keyguard.feature.autofillkeyboard.FieldRef
import com.artemchep.keyguard.feature.home.vault.component.ObscureChar
import com.artemchep.keyguard.ui.concealedText
import kotlinx.coroutines.flow.first

/** The most digits of a card number that its preview shows. */
private const val CARD_NUMBER_PREVIEW_DIGITS = 4

/** The fields of a login, in the order the Fields view lists them. */
private val LoginFieldKinds = listOf(
    FieldDescriptorKind.Username,
    FieldDescriptorKind.Password,
)

private val CardFieldKinds = listOf(
    FieldDescriptorKind.CardholderName,
    FieldDescriptorKind.CardNumber,
    FieldDescriptorKind.CardExpiryMonth,
    FieldDescriptorKind.CardExpiryYear,
    FieldDescriptorKind.CardExpiry,
    FieldDescriptorKind.CardSecurityCode,
)

private val IdentityFieldKinds = listOf(
    FieldDescriptorKind.IdentityTitle,
    FieldDescriptorKind.IdentityFirstName,
    FieldDescriptorKind.IdentityMiddleName,
    FieldDescriptorKind.IdentityLastName,
    FieldDescriptorKind.IdentityUsername,
    FieldDescriptorKind.IdentityCompany,
    FieldDescriptorKind.IdentityEmail,
    FieldDescriptorKind.IdentityPhone,
    FieldDescriptorKind.IdentityAddress1,
    FieldDescriptorKind.IdentityAddress2,
    FieldDescriptorKind.IdentityAddress3,
    FieldDescriptorKind.IdentityCity,
    FieldDescriptorKind.IdentityState,
    FieldDescriptorKind.IdentityPostalCode,
    FieldDescriptorKind.IdentityCountry,
)

/** The fields whose values are secrets. The view masks them. */
private val ConcealedFieldKinds = setOf(
    FieldDescriptorKind.Password,
    FieldDescriptorKind.OneTimeCode,
    FieldDescriptorKind.OneTimeCodeDigits,
    FieldDescriptorKind.CardNumber,
    FieldDescriptorKind.CardSecurityCode,
    FieldDescriptorKind.Hidden,
)

/**
 * The fields of the item that the keyboard can type, without their
 * values: the login, card and identity fields that have a value, the
 * one-time code, also digit by digit, and the custom text and hidden
 * fields. Leaves out notes, custom boolean fields and custom fields
 * linked to another field.
 */
internal fun DSecret.toAutofillKeyboardFields(): List<AutofillKeyboardField> {
    val codeKinds = if (login?.totp != null) {
        listOf(
            FieldDescriptorKind.OneTimeCode,
            FieldDescriptorKind.OneTimeCodeDigits,
        )
    } else {
        emptyList()
    }
    val builtIns = LoginFieldKinds.filter { builtInFieldValue(it) != null } +
        codeKinds +
        (CardFieldKinds + IdentityFieldKinds).filter { builtInFieldValue(it) != null }
    val builtInFields = builtIns.map { kind ->
        AutofillKeyboardField(
            ref = FieldRef.BuiltIn(kind),
            kind = kind,
            label = null,
        )
    }
    val customFields = fields.mapIndexedNotNull { index, field ->
        val kind = field.autofillKeyboardKind()
            ?.takeUnless { field.value.isNullOrBlank() }
        kind?.let {
            AutofillKeyboardField(
                ref = FieldRef.Custom(index),
                kind = kind,
                label = field.name?.takeIf { it.isNotBlank() },
            )
        }
    }
    return builtInFields + customFields
}

/** The kind of a custom field the keyboard types, or null if it types none of its kind. */
private fun DSecret.Field.autofillKeyboardKind(): FieldDescriptorKind? = when (type) {
    DSecret.Field.Type.Text -> FieldDescriptorKind.Text
    DSecret.Field.Type.Hidden -> FieldDescriptorKind.Hidden
    // A switch, not text.
    DSecret.Field.Type.Boolean,
    // Points to another field and has no value of its own.
    DSecret.Field.Type.Linked,
    -> null
}

/**
 * The value of a field of the item's type, or null if it has none. The
 * one-time code is not stored, see [autofillKeyboardFieldValue].
 */
@Suppress("CyclomaticComplexMethod") // One branch per field.
internal fun DSecret.builtInFieldValue(kind: FieldDescriptorKind): String? = when (kind) {
    FieldDescriptorKind.Username -> login?.username
    FieldDescriptorKind.Password -> login?.password
    FieldDescriptorKind.CardholderName -> card?.cardholderName
    FieldDescriptorKind.CardNumber -> card?.number
    FieldDescriptorKind.CardExpiryMonth -> card?.expMonth
    FieldDescriptorKind.CardExpiryYear -> card?.expYear
    FieldDescriptorKind.CardExpiry -> card?.let(::cardExpiryOf)
    FieldDescriptorKind.CardSecurityCode -> card?.code
    FieldDescriptorKind.IdentityTitle -> identity?.title
    FieldDescriptorKind.IdentityFirstName -> identity?.firstName
    FieldDescriptorKind.IdentityMiddleName -> identity?.middleName
    FieldDescriptorKind.IdentityLastName -> identity?.lastName
    FieldDescriptorKind.IdentityUsername -> identity?.username
    FieldDescriptorKind.IdentityCompany -> identity?.company
    FieldDescriptorKind.IdentityEmail -> identity?.email
    FieldDescriptorKind.IdentityPhone -> identity?.phone
    FieldDescriptorKind.IdentityAddress1 -> identity?.address1
    FieldDescriptorKind.IdentityAddress2 -> identity?.address2
    FieldDescriptorKind.IdentityAddress3 -> identity?.address3
    FieldDescriptorKind.IdentityCity -> identity?.city
    FieldDescriptorKind.IdentityState -> identity?.state
    FieldDescriptorKind.IdentityPostalCode -> identity?.postalCode
    FieldDescriptorKind.IdentityCountry -> identity?.country
    FieldDescriptorKind.OneTimeCode,
    FieldDescriptorKind.OneTimeCodeDigits,
    FieldDescriptorKind.Text,
    FieldDescriptorKind.Hidden,
    -> null
}?.takeIf { it.isNotBlank() }

/**
 * The expiry date of the [card] as MM/YY, formatted as the vault copies
 * it, or null unless it has both the month and the year.
 */
private fun cardExpiryOf(card: DSecret.Card): String? {
    val month = card.expMonth?.trim()?.takeIf { it.isNotEmpty() }
    val year = card.expYear?.trim()?.takeIf { it.isNotEmpty() }
    return if (month != null && year != null) {
        "${month.takeLast(2).padStart(2, '0')}/${year.takeLast(2)}"
    } else {
        null
    }
}

/**
 * The value of the [field] of the item, read now, or null if it has none.
 * A one-time code is generated now.
 */
internal suspend fun DSecret.autofillKeyboardFieldValue(
    field: FieldRef,
    getTotpCode: GetTotpCode,
): String? = when (field) {
    is FieldRef.Custom -> fields
        .getOrNull(field.index)
        ?.takeIf { it.autofillKeyboardKind() != null }
        ?.value

    is FieldRef.BuiltIn -> when (field.kind) {
        FieldDescriptorKind.OneTimeCode,
        FieldDescriptorKind.OneTimeCodeDigits,
        -> login?.totp?.token?.let { token ->
            getTotpCode(token).first().getOrNull()?.code
        }

        else -> builtInFieldValue(field.kind)
    }
}?.takeIf { it.isNotEmpty() }

/**
 * What the Fields view shows next to each field: a plain value as it is,
 * a secret masked. A card number shows at most its last digits. The
 * one-time code has no preview.
 */
internal fun DSecret.autofillKeyboardFieldPreviews(
    fields: List<AutofillKeyboardField>,
): Map<FieldRef, String> = fields
    .mapNotNull { field ->
        val preview = when (field.kind) {
            FieldDescriptorKind.OneTimeCode,
            FieldDescriptorKind.OneTimeCodeDigits,
            -> null

            FieldDescriptorKind.CardNumber -> builtInFieldValue(field.kind)
                ?.let(::cardNumberPreviewOf)

            else -> field.previewOf(
                value = when (val ref = field.ref) {
                    is FieldRef.BuiltIn -> builtInFieldValue(ref.kind)
                    is FieldRef.Custom -> this.fields.getOrNull(ref.index)?.value
                },
            )
        }
        preview?.let { field.ref to it }
    }
    .toMap()

private fun AutofillKeyboardField.previewOf(value: String?): String? = when {
    value.isNullOrBlank() -> null
    kind in ConcealedFieldKinds -> concealedText()
    // One line, as the vault list shows it.
    else -> value.lineSequence().first()
}

/** The card [number] masked, with at most its last 4 digits. */
internal fun cardNumberPreviewOf(number: String): String {
    val digits = number.filter(Char::isDigit)
    val mask = ObscureChar.toString().repeat(CARD_NUMBER_PREVIEW_DIGITS)
    // A number this short would show whole.
    return if (digits.length > CARD_NUMBER_PREVIEW_DIGITS * 2) {
        "$mask ${digits.takeLast(CARD_NUMBER_PREVIEW_DIGITS)}"
    } else {
        concealedText()
    }
}
