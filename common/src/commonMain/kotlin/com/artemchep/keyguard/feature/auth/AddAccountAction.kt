package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactory
import com.artemchep.keyguard.feature.auth.keepass.KeePassLoginRoute
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver

/** All account entry points close their own login route after authentication succeeds. */
internal fun addAccountAction(
    factory: BitwardenLoginRouteFactory,
    navigate: (NavigationIntent) -> Unit,
): (AccountType) -> Unit = { type ->
    val login = when (type) {
        AccountType.BITWARDEN -> factory.create()
        AccountType.KEEPASS -> KeePassLoginRoute
    }
    val route = registerRouteResultReceiver(login) { navigate(NavigationIntent.Pop) }
    navigate(NavigationIntent.NavigateToRoute(route))
}
