package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactory
import com.artemchep.keyguard.feature.home.settings.accounts.model.AddAccountOption
import com.artemchep.keyguard.feature.home.settings.accounts.model.route
import com.artemchep.keyguard.feature.navigation.NavigationIntent

/** Provider logins report success. Native setup closes its own stack, including any pairing screen. */
internal fun addAccountAction(
    factory: BitwardenLoginRouteFactory,
    navigate: (NavigationIntent) -> Unit,
): (AddAccountOption) -> Unit = { option ->
    val route = option.route(factory) { navigate(NavigationIntent.Pop) }
    navigate(NavigationIntent.NavigateToRoute(route))
}
