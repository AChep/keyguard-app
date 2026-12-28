package com.artemchep.keyguard.feature.editor.model

import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.common.model.icon.AccountIcons

data class EditorOwnership(
    val account: Element? = null,
    val organization: Element? = null,
    val collection: Element? = null,
    val folder: Element? = null,
    val onClick: (() -> Unit)? = null,
) {
    data class Element(
        val readOnly: Boolean,
        val items: List<Item> = emptyList(),
    ) {
        data class Item(
            val key: String,
            val title: String,
            val text: String? = null,
            val stub: Boolean = false,
            val accentColors: AccentColors? = null,
            val accountIcons: AccountIcons = AccountIcons(),
        )
    }
}

data class OwnershipElementHolder<out T>(
    val value: T,
    val element: EditorOwnership.Element?,
)
