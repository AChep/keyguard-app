package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

internal data class LinkedVaultRoute(val accountId: String? = null) : Route {
    @Composable
    override fun Content() = LinkedVaultScreen(accountId)
}
