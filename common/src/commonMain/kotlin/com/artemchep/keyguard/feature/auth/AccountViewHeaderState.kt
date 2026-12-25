package com.artemchep.keyguard.feature.auth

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
)

fun AccountViewState.toAccountViewHeaderState(): AccountViewHeaderState {
    val details = content as? AccountViewState.Content.Data
    val data = details?.data
    return AccountViewHeaderState(
        isLoading = content is AccountViewState.Content.Skeleton,
        logoImageRes = data?.type?.logoImageRes,
        host = data?.host,
        name = details?.accountName?.value?.takeIf { it.isNotBlank() }
            ?: data?.username?.takeIf { it.isNotBlank() }
            ?: data?.type?.fullName,
        nameActions = details?.accountName?.dropdown.orEmpty(),
    )
}
