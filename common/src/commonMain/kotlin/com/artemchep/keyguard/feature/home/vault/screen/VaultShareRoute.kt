package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.common.service.browser.ShareUnlock
import com.artemchep.keyguard.common.service.browser.VaultShareClient
import com.artemchep.keyguard.common.service.browser.VaultShareSession
import com.artemchep.keyguard.common.service.browser.VaultShareSessionManager
import com.artemchep.keyguard.common.service.browser.phoneShare
import com.artemchep.keyguard.common.service.browser.webShare
import com.artemchep.keyguard.common.service.deeplink.DeeplinkService
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessRoute
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.LocalNavigationRouter
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.qr.ScanQrRouteFactory
import com.artemchep.keyguard.feature.qr.VaultQrScan
import com.artemchep.keyguard.feature.sharing.ShareProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope

internal class VaultShareRoute(
    private val scanner: ScanQrRouteFactory,
    private val profile: ShareProfile,
    private val itemId: String? = null,
    private var sessionId: String? = null,
    private val initial: VaultQrScan? = null,
) : Route {
    @Composable
    override fun Content() {
        val koin = currentKoinScope()
        val controller = LocalNavigationController.current
        val session = produceScreenState<VaultShareSession?>("vault_share", initial = null) {
            withContext(Dispatchers.Main.immediate) {
                val manager = koin.get<VaultShareSessionManager>()
                val id = sessionId
                val run = if (id != null) {
                    manager.resume(id)
                } else {
                    manager.open { scope, promote ->
                        when (profile) {
                            ShareProfile.Fill -> VaultShareClient.Fill(koin.phoneShare(scope, promote))
                            ShareProfile.Web -> VaultShareClient.Web(koin.webShare(scope, itemId, promote))
                        }
                    }
                }
                if (run == null) {
                    controller.queue(NavigationIntent.Pop)
                } else {
                    sessionId = run.id
                    screenScope.coroutineContext.job.invokeOnCompletion { run.detach() }
                }
                flowOf(run)
            }
        } ?: return

        fun scan(submit: (String) -> Unit) {
            if (initial != null) {
                initial.take()?.let(submit)
                return
            }
            val route = registerRouteResultReceiver(scanner.create()) { raw ->
                controller.queue(NavigationIntent.Pop)
                submit(raw)
            }
            controller.queue(NavigationIntent.NavigateToRoute(route))
        }

        when (val owner = session.client) {
            is VaultShareClient.Fill -> PhoneShareScreen(owner.share, session, initial != null) {
                scan(owner.share::scan)
            }

            is VaultShareClient.Web -> WebShareScreen(owner.share, session, initial != null) { view ->
                scan { view.submit(it) }
            }
        }
    }

    fun shows(id: String) = sessionId == id
}

/** A notification can only return to a confirmed browser connection in this unlocked vault. */
@Composable
internal fun VaultShareResumeEffect(
    deeplinks: DeeplinkService,
    top: Route?,
) {
    val koin = currentKoinScope()
    val controller = LocalNavigationController.current
    val current by rememberUpdatedState(top)
    LaunchedEffect(deeplinks, koin, controller) {
        deeplinks.getFlow(DeeplinkService.VAULT_SHARE).filterNotNull().collect { id ->
            deeplinks.clear(DeeplinkService.VAULT_SHARE)
            if ((current as? VaultShareRoute)?.shows(id) == true) return@collect
            val session = koin.getOrNull<VaultShareSessionManager>()?.resume(id) ?: return@collect
            val profile = when (session.client) {
                is VaultShareClient.Fill -> ShareProfile.Fill
                is VaultShareClient.Web -> ShareProfile.Web
            }
            val route = VaultShareRoute(koin.get(), profile, sessionId = id)
            controller.queue(
                NavigationIntent.NavigateToRoute(route, NavigationIntent.NavigateToRoute.LaunchMode.SINGLE),
            )
        }
    }
}

/** Both native hosts present the vault's normal password and biometric challenge. */
fun ShareUnlock.showAccessDialog(navigate: (NavigationIntent.NavigateToRoute) -> Boolean) {
    present { answer ->
        val route = registerRouteResultReceiver(ElevatedAccessRoute()) { result ->
            answer(result is ElevatedAccessResult.Allow)
        }
        if (!navigate(NavigationIntent.NavigateToRoute(route))) answer(false)
    }
}

@Composable
internal fun ShareUnlockEffect(unlock: ShareUnlock?) {
    if (unlock == null) return
    val controller = LocalNavigationController.current
    val stack by rememberUpdatedState(LocalNavigationRouter.current)
    DisposableEffect(unlock) {
        var dialog: Route? = null
        unlock.showAccessDialog { intent ->
            dialog = intent.route
            controller.queue(intent)
            true
        }
        onDispose {
            // An expired request must not leave its authentication dialog over the result.
            val top = stack.value.lastOrNull()
            if (top != null && top.route === dialog) {
                controller.queue(NavigationIntent.PopById(top.id, exclusive = false))
            }
        }
    }
}
