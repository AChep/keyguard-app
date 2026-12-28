package com.artemchep.keyguard.feature.home.settings.accounts

import com.artemchep.keyguard.feature.home.settings.accounts.model.AddAccountOption

fun interface AccountListStateWrapper {
    fun unwrap(
        onAddAccount: (AddAccountOption) -> Unit,
    ): AccountListState
}
