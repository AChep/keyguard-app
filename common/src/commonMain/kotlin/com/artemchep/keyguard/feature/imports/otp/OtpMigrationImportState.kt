package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.ui.ContextItem

@Immutable
data class OtpMigrationImportState(
    val items: List<Item> = emptyList(),
    /**
     * The multi-code exports with codes that are not scanned yet.
     */
    val batches: List<BatchProgress> = emptyList(),
    val summary: Summary = Summary(),
    val copyText: CopyText? = null,
    /**
     * Reads a scanned QR code or a pasted link.
     */
    val onScanned: ((String) -> Unit)? = null,
    val onPasteLink: (() -> Unit)? = null,
    val isImporting: Boolean = false,
    val onImport: (() -> Unit)? = null,
) {
    @Immutable
    data class Item(
        val key: String,
        val title: String,
        val text: String?,
        val icon: VaultItemIcon,
        val accent: AccentColors,
        val totpToken: TotpToken,
        val target: Target,
        /**
         * `true` if the account is imported.
         */
        val included: Boolean,
        val onIncludedChange: (Boolean) -> Unit,
        /**
         * The name of an item that already holds this account.
         */
        val inVault: String?,
        /**
         * `true` if the import replaces a different
         * one-time password of the target item.
         */
        val replaces: Boolean,
        /**
         * The targets to choose from.
         */
        val actions: List<ContextItem>,
    )

    @Immutable
    sealed interface Target {
        data object New : Target

        data class Existing(
            val name: String,
        ) : Target
    }

    /**
     * The writes the import makes.
     */
    @Immutable
    data class Summary(
        val createCount: Int = 0,
        val updateCount: Int = 0,
        val replaceCount: Int = 0,
    ) {
        val count: Int get() = createCount + updateCount
    }

    @Immutable
    data class BatchProgress(
        val scanned: Int,
        val total: Int,
    )
}
