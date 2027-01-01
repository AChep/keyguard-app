package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.common.model.icon.AccountIcons
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import arrow.optics.optics
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.NativeCollectionsCardState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeVaultHeroState
import com.artemchep.keyguard.feature.detail.DetailVersion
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
            val accountIcons: AccountIcons = AccountIcons(),
            val version: DetailVersion? = null,
        ) : Content {
            companion object;

            /** Apple and Wear use plain list rows for the name actions and account badges. */
            val itemsWithName: List<VaultViewItem>
                get() = buildList {
                    accountName?.let { add(it) }
                    items.mapTo(this) { it.withAccountStatus() }
                }

            data class PrimaryAction(
                val text: String = "",
                val icon: ImageVector? = null,
                val onClick: (() -> Unit)? = null,
            )
        }
    }
}

// The account producer refreshes the badge snapshots with each new profile.
// Keep the value itself intact for copy and large type.
private fun VaultViewItem.withAccountStatus(): VaultViewItem = when (this) {
    is VaultViewItem.Value -> {
        val labels = listOfNotNull(title, badge?.text) + badge2.mapNotNull { it.value?.text }
        if (labels.size > 1) copy(title = labels.joinToString(" · ")) else this
    }
    is VaultViewItem.Action -> badge?.let {
        copy(text = listOfNotNull(it.text, text).joinToString(" · "))
    } ?: this
    else -> this
}
