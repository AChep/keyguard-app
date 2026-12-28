package com.artemchep.keyguard.feature.confirmation.organization

import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.ui.SimpleNote

data class AccountChangeWarning(
    val sourceAccountIds: Set<String>,
    val note: SimpleNote,
    val blocksConfirmation: Boolean = false,
    /** When set, only a copy within this provider's same account preserves the data. */
    val preservedWithin: AccountType? = null,
) {
    fun appliesTo(accountId: String?, type: AccountType? = null): Boolean =
        (preservedWithin != null && preservedWithin != type) ||
            (accountId != null && sourceAccountIds.any { it != accountId })
}
