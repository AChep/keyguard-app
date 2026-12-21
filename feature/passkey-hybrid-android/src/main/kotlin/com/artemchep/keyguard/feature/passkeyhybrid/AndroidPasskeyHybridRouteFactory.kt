package com.artemchep.keyguard.feature.passkeyhybrid

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.passkeys.PasskeyHybridRouteFactory
import com.artemchep.keyguard.feature.qr.VaultQrScan

object AndroidPasskeyHybridRouteFactory : PasskeyHybridRouteFactory {
    override fun create(scan: VaultQrScan?): Route = HybridSignInRoute(scan)
}

internal class HybridSignInRoute(private val scan: VaultQrScan? = null) : Route {
    @Composable
    override fun Content() {
        HybridSignInScreen(produceHybridSignInState(), scan)
    }
}
