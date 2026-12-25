package com.artemchep.keyguard.feature.auth

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import arrow.optics.optics
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.NativeCollectionsCardState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeVaultHeroState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.ui.ContextItem

@Immutable
@optics
data class AccountViewState(
    val content: Content = Content.Skeleton,
) {
    companion object;

    @optics
    sealed interface Content {
        companion object;

        data object Skeleton : Content

        data object NotFound : Content

        @optics
        data class Data(
            val data: DAccount,
            val items: List<VaultViewItem>,
            val actions: List<ContextItem>,
            val accountName: VaultViewItem.Value? = null,
            val primaryAction: PrimaryAction? = null,
            val onOpenWebVault: (() -> Unit)? = null,
            val onOpenLocalVault: (() -> Unit)? = null,
            /** How the sync of a native account is doing, at the top of the screen; `null` for other accounts. */
            val nativeHero: NativeVaultHeroState? = null,
            /** The collections of a shareable native account, under the overview; `null` for other accounts. */
            val nativeCollections: NativeCollectionsCardState? = null,
            val sync: AccountSyncState? = null,
        ) : Content {
            companion object;

            /** Apple and Wear offer copy and large type from a value row instead of a clickable title. */
            val itemsWithName: List<VaultViewItem>
                get() = if (accountName != null) listOf(accountName) + items else items

            data class PrimaryAction(
                val text: String = "",
                val icon: ImageVector? = null,
                val onClick: (() -> Unit)? = null,
            )
        }
    }
}
