package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.applink.AppLinkPairScreen
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.passkeys.PasskeyHybridRouteFactory
import com.artemchep.keyguard.feature.qr.ScanQrRouteFactory
import com.artemchep.keyguard.feature.qr.VaultQrAction
import com.artemchep.keyguard.feature.qr.VaultQrCapabilities
import com.artemchep.keyguard.feature.qr.VaultQrScan
import com.artemchep.keyguard.feature.qr.produceLoadQrStateWithEffects
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.scanqr_load_from_image
import com.artemchep.keyguard.res.scanqr_title
import com.artemchep.keyguard.res.scanqr_unsupported_error
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

internal data class VaultScanAction(
    val title: StringResource,
    val onClick: () -> Unit,
)

@Composable
internal fun vaultScanAction(): VaultScanAction? {
    val controller = LocalNavigationController.current
    val koin = currentKoinScope()
    val camera = remember(koin) { koin.getOrNull<ScanQrRouteFactory>() }
    val passkeys = remember(koin) { koin.getOrNull<PasskeyHybridRouteFactory>() }

    fun open(scan: VaultQrScan) {
        val route = when (scan.action) {
            VaultQrAction.PASSKEY -> passkeys?.create(scan)
            VaultQrAction.BROWSER -> camera?.let { VaultShareRoute(it, ShareProfile.Fill, initial = scan) }
            VaultQrAction.WEB -> camera?.let { VaultShareRoute(it, ShareProfile.Web, initial = scan) }
            else -> ScannedRoute(scan)
        }
        controller.queue(NavigationIntent.NavigateToRoute(route ?: UnsupportedScan))
    }

    val onClick: () -> Unit = if (camera != null) {
        {
            val route = registerRouteResultReceiver(camera.createVault(passkeys = passkeys != null)) { scan ->
                controller.queue(NavigationIntent.Pop)
                open(scan)
            }
            controller.queue(NavigationIntent.NavigateToRoute(route))
        }
    } else {
        val capabilities = remember { VaultQrCapabilities(webSharing = false, passkeys = false) }
        val load = produceLoadQrStateWithEffects { open(VaultQrScan.read(it, live = false, capabilities)) }
        load?.onSelectFile ?: return null
    }
    return VaultScanAction(
        title = if (camera != null) Res.string.scanqr_title else Res.string.scanqr_load_from_image,
        onClick = onClick,
    )
}

private class ScannedRoute(private val scan: VaultQrScan) : Route {
    @Composable
    override fun Content() {
        when (scan.action) {
            VaultQrAction.PAIR -> AppLinkPairScreen(scan = true, initial = scan)
            VaultQrAction.MIGRATION -> ScannedMigrationScreen(scan)
            VaultQrAction.AUTHENTICATOR -> ScannedAuthenticatorScreen(scan)
            else -> UnsupportedScan.Content()
        }
    }
}

private object UnsupportedScan : Route {
    @Composable
    override fun Content() {
        ShareResult(Res.string.scanqr_title, Res.string.scanqr_unsupported_error)
    }
}
