package com.artemchep.keyguard.feature.autofillkeyboard

/** What a field of an item is. The adapter picks the field's icon by it, and its label too, unless it's custom. */
enum class FieldDescriptorKind {
    Username,
    Password,
    OneTimeCode,

    /** Types the one-time code one digit at a time, for a code split into one field per digit. */
    OneTimeCodeDigits,
    CardholderName,
    CardNumber,
    CardExpiryMonth,
    CardExpiryYear,

    /** The card's expiry month and year, as MM/YY. */
    CardExpiry,
    CardSecurityCode,
    IdentityTitle,
    IdentityFirstName,
    IdentityMiddleName,
    IdentityLastName,
    IdentityUsername,
    IdentityCompany,
    IdentityEmail,
    IdentityPhone,
    IdentityAddress1,
    IdentityAddress2,
    IdentityAddress3,
    IdentityCity,
    IdentityState,
    IdentityPostalCode,
    IdentityCountry,

    /** A custom text field. */
    Text,

    /** A custom hidden field. */
    Hidden,
}

/** Points to a field of an item. The value is resolved from the vault when it is typed. */
sealed interface FieldRef {
    /** A field of the item's type, such as the card number. */
    data class BuiltIn(
        val kind: FieldDescriptorKind,
    ) : FieldRef {
        init {
            require(kind != FieldDescriptorKind.Text && kind != FieldDescriptorKind.Hidden) {
                "A custom field is pointed to by its index."
            }
        }
    }

    /** The custom field at [index] in the item's custom fields. */
    data class Custom(
        val index: Int,
    ) : FieldRef
}

/** A field of an item that the Fields view lists, described without its value. */
data class AutofillKeyboardField(
    val ref: FieldRef,
    val kind: FieldDescriptorKind,
    /**
     * The name of a custom field, if it has one. Null for the fields of
     * the item's type: the adapter labels them by their [kind].
     */
    val label: String?,
)

/**
 * What the Fields view shows the fields of: the item selected in a
 * context, for one input. The view closes when any of it changes.
 */
data class FieldsTarget(
    val inputSessionId: Long,
    val context: AutofillKeyboardContext,
    val item: ItemRef,
)

/**
 * Returns what to open the Fields view for, or null if the Fields key
 * doesn't apply. The adapter keeps it, see [AutofillKeyboardInput.fieldsTarget].
 */
fun AutofillKeyboardActions.onFields(
    state: AutofillKeyboardState,
    input: AutofillKeyboardInput,
): FieldsTarget? {
    val editor = input.editor
    return if (state is AutofillKeyboardState.Items && state.fieldsKey && editor != null) {
        FieldsTarget(
            inputSessionId = editor.inputSessionId,
            context = state.context,
            item = state.selected,
        )
    } else {
        null
    }
}

/** Returns true if the Fields view closes. */
fun AutofillKeyboardActions.onFieldsBack(state: AutofillKeyboardState): Boolean =
    state is AutofillKeyboardState.Fields

/** The field a fill key types. */
internal val FillKey.fieldKind: FieldDescriptorKind
    get() = when (this) {
        FillKey.Username -> FieldDescriptorKind.Username
        FillKey.Password -> FieldDescriptorKind.Password
        FillKey.Code -> FieldDescriptorKind.OneTimeCode
    }

/**
 * The item has a field that its fill [keys] don't type, e.g. a custom
 * field or the code digit by digit. Without fill keys, that is any field.
 */
internal fun AutofillKeyboardItem.hasFieldsBeyond(keys: List<FillKey>): Boolean {
    val typedByKeys = keys.mapTo(mutableSetOf()) { it.fieldKind }
    return fields.any { it.kind !in typedByKeys }
}
