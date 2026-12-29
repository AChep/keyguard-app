package com.artemchep.keyguard.feature.auth

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.RouteDescriptor

data class AccountViewRoute(
    val accountId: AccountId,
) : Route {
    override val descriptor get() = RouteDescriptor.AccountView(accountId.id)

    @Composable
    override fun Content() {
        AccountViewScreen(
            accountId = accountId,
        )
    }
}
