package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.RouteDescriptor

/** An access request of an account, to confirm or deny. */
data class AuthRequestRoute(
    val accountId: AccountId,
    val requestId: String,
) : Route {
    override val descriptor get() = RouteDescriptor.AuthRequest(
        accountId = accountId.id,
        requestId = requestId,
    )

    @Composable
    override fun Content() {
        AuthRequestScreen(
            accountId = accountId,
            requestId = requestId,
        )
    }
}
