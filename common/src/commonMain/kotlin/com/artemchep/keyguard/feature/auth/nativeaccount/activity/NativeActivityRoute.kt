package com.artemchep.keyguard.feature.auth.nativeaccount.activity

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

data class NativeActivityRoute(val accountId: String) : Route {
    @Composable
    override fun Content() {
        NativeActivityScreen(
            accountId = accountId,
        )
    }
}
