package com.artemchep.keyguard.feature.autofillkeyboard

/** Points to a vault item. The value is resolved from the vault at fill time. */
data class ItemRef(
    val accountId: String,
    val cipherId: String,
)

/** A matched vault item, described without any of its values. */
data class AutofillKeyboardItem(
    val ref: ItemRef,
    val title: String,
    val subtitle: String?,
    val favorite: Boolean,
    /** The item asks to verify the user before it is filled. */
    val reprompt: Boolean,
    /**
     * The fields the Fields view lists, in the order it lists them. The
     * fill keys show for the fields they type.
     */
    val fields: List<AutofillKeyboardField> = emptyList(),
)

sealed interface VaultInput {
    data object Loading : VaultInput

    data object Locked : VaultInput

    data class Open(
        /** The items that match the context, best first. */
        val items: List<AutofillKeyboardItem>,
        /** The context is blocked for autofill. */
        val blocked: Boolean,
    ) : VaultInput
}
