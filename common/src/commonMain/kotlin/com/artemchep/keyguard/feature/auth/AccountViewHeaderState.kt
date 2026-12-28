package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.common.model.icon.AccountIcons
import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.ui.ContextItem
import org.jetbrains.compose.resources.DrawableResource

@Immutable
data class AccountViewHeaderState(
    val isLoading: Boolean,
    val logoImageRes: DrawableResource?,
    val host: String?,
    val name: String?,
    val nameActions: List<ContextItem>,
    val icons: AccountIcons = AccountIcons(),
)

internal val AccountViewState.Content.Data.headerName: String
    get() = accountName?.value?.takeIf { it.isNotBlank() }
        ?: data.username?.takeIf { it.isNotBlank() }
        ?: data.type.fullName

fun AccountViewState.toAccountViewHeaderState(): AccountViewHeaderState {
    val details = content as? AccountViewState.Content.Data
    val data = details?.data
    val name = details?.headerName
    return AccountViewHeaderState(
        isLoading = content is AccountViewState.Content.Skeleton,
        logoImageRes = data?.type?.logoImageRes,
        host = data?.host?.takeIf { it.isNotBlank() && it != name },
        name = name,
        nameActions = details?.accountName?.dropdown.orEmpty(),
        icons = details?.accountIcons ?: AccountIcons(),
    )
}
