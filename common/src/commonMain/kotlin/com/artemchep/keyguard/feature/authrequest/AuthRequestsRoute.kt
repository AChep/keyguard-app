package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.RouteDescriptor

/** The pending access requests of all the accounts. */
data object AuthRequestsRoute : Route {
    override val descriptor get() = RouteDescriptor.AuthRequests

    @Composable
    override fun Content() {
        AuthRequestsScreen()
    }
}
