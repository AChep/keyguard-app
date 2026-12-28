package com.artemchep.keyguard.feature.auth.storage

import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.provider.bitwarden.usecase.AccountStorage
import com.artemchep.keyguard.res.*

internal data class AccountStorageState(
    val type: AccountType,
    val total: String,
    val parts: List<Part>,
    val organizations: List<Row>,
    val offline: Row?,
    val database: Row?,
    val largest: List<LargestFile>,
) {
    data class Part(
        val kind: AccountStorage.Kind,
        val title: String,
        val count: Int,
        val size: String,
        val bytes: Long,
        val onClick: (() -> Unit)? = null,
    )

    data class LargestFile(
        val title: String,
        val kind: AccountStorage.Kind,
        val category: String,
        val size: String,
        val fraction: Float,
        val onClick: () -> Unit,
    )

    data class Row(
        val id: String,
        val title: String,
        val subtitle: String,
        val size: String,
        val onClick: (() -> Unit)? = null,
    )
}

internal val AccountType.storageTitle
    get() = when (this) {
        AccountType.BITWARDEN -> Res.string.account_storage_personal
        AccountType.KEEPASS -> Res.string.account_storage_unique
        AccountType.NATIVE -> Res.string.storage_title
    }
