package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.export.ExportRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.ui.buildContextItems

internal data class AccountVaultCounts(
    val individual: Int,
    val shared: Int,
) {
    val total: Int get() = individual + shared
}

internal fun accountVaultCounts(
    ciphers: List<DSecret>,
    accountId: AccountId,
): AccountVaultCounts {
    var individual = 0
    var shared = 0
    for (cipher in ciphers) {
        if (cipher.accountId != accountId.id || cipher.deletedDate != null) continue
        if (cipher.organizationId == null) individual++ else shared++
    }
    return AccountVaultCounts(individual, shared)
}

internal suspend fun AccountVaultCounts.exports(
    translator: TranslatorScope,
    accountId: AccountId,
    navigate: (NavigationIntent) -> Unit,
): VaultViewItem.QuickActions? {
    if (CurrentPlatform.hasWatch() || total == 0) return null
    val actions = buildContextItems {
        if (individual > 0) {
            this += ExportRoute.actionOrNull(translator, accountId, individual = true, navigate = navigate)
        }
        if (shared > 0) {
            this += ExportRoute.actionOrNull(translator, accountId, individual = false, navigate = navigate)
        }
    }
    return actions.takeIf { it.isNotEmpty() }?.let {
        VaultViewItem.QuickActions(id = AccountItemIds.EXPORTS, actions = it)
    }
}
