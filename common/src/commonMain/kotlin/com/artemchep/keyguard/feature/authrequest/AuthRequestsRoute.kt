package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.RouteDescriptor

/** The pending access requests of an account. */
data class AuthRequestsRoute(
    val accountId: AccountId,
) : Route {
    override val descriptor get() = RouteDescriptor.AuthRequests(
        accountId = accountId.id,
    )

    @Composable
    override fun Content() {
        AuthRequestsScreen(
            accountId = accountId,
        )
    }
}
