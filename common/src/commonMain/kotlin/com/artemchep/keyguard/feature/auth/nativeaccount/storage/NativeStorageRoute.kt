package com.artemchep.keyguard.feature.auth.nativeaccount.storage

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

data class NativeStorageRoute(val accountId: String) : Route {
    @Composable
    override fun Content() {
        NativeStorageScreen(accountId)
    }
}
