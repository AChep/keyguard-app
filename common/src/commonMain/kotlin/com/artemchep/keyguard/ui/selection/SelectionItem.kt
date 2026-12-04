package com.artemchep.keyguard.ui.selection

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon

/**
 * One selected item, as the selection popup shows it.
 */
@Immutable
data class SelectionItem(
    /** The key the selection handle stores for this item. */
    val key: String,
    val title: String,
    val text: String? = null,
    val icon: VaultItemIcon? = null,
    val accent: AccentColors? = null,
)
