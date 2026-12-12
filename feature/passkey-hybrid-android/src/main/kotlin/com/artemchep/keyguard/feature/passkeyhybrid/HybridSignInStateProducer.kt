package com.artemchep.keyguard.feature.passkeyhybrid

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.common.service.http.proxy.KeyguardNetworkProxyJvm
import com.artemchep.keyguard.common.usecase.AddCipherUsedPasskeyHistory
import com.artemchep.keyguard.common.usecase.AddCredentialCipher
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetPasskeyRelayServer
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.PutPasskeyRelayServer
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.navigation.state.rememberScreenState
import com.artemchep.keyguard.feature.passkeyhybrid.presentation.HybridSessionProducer
import com.artemchep.keyguard.feature.passkeyhybrid.presentation.HybridSessionState
import com.artemchep.keyguard.feature.passkeys.HybridVaultAdapter
import com.artemchep.keyguard.util.fidohybrid.HybridRelay
import com.artemchep.keyguard.util.fidohybrid.HybridTransport
import com.artemchep.keyguard.util.fidohybrid.OkHttpHybridTunnelConnector
import com.artemchep.keyguard.util.webauthn.WebAuthnAuthenticator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
internal fun produceHybridSignInState(): HybridSessionState {
    val koin = currentKoinScope()
    val context = LocalContext.current.applicationContext
    val getSession = koin.get<GetVaultSession>()
    val getCiphers = koin.get<GetCiphers>()
    val getProfiles = koin.get<GetProfiles>()
    val authenticator = koin.get<WebAuthnAuthenticator>()
    val recordUsage = koin.get<AddCipherUsedPasskeyHistory>()
    val canWrite = koin.get<GetCanWrite>()
    val collections = koin.get<GetCollections>()
    val addCredential = koin.get<AddCredentialCipher>()
    val networkProxy = koin.get<KeyguardNetworkProxyJvm>()
    return produceScreenState(
        key = "passkey_hybrid",
        initial = HybridSessionState(),
        args = arrayOf(getCiphers),
    ) {
        // One client for the screen, not one per scan.
        val connector = OkHttpHybridTunnelConnector(configure = networkProxy::install)
        HybridSessionProducer(
            scope = screenScope,
            vault =
                HybridVaultAdapter(
                    getSession = getSession,
                    visibleCiphers = filterHiddenProfiles(getCiphers, getProfiles),
                    ciphers = getCiphers(),
                    canWrite = canWrite(),
                    collections = collections(),
                    addCredential = addCredential,
                    recordUsage = recordUsage,
                ),
            authenticator = authenticator,
            transport = { qr, relay, guard, waiting, handler ->
                HybridTransport(authenticator.aaguid(), relay).run(
                    qr = qr,
                    connector = connector,
                    advertiser = AndroidHybridAdvertiser(context),
                    onWaiting = waiting,
                    authenticator = handler,
                    guard = guard,
                )
            },
        ).state
    }
}

internal class HybridRelaySelection(
    val server: PasskeyRelayServer,
    private val save: (PasskeyRelayServer) -> Job,
) {
    private var saving by mutableStateOf(false)

    private val selectedRelay = when (server) {
        PasskeyRelayServer.Google -> HybridRelay.GOOGLE
        PasskeyRelayServer.Apple -> HybridRelay.APPLE
        is PasskeyRelayServer.Custom -> HybridRelay(server.domainId)
    }

    val relay: HybridRelay?
        get() = selectedRelay.takeUnless { saving }

    fun onSelect(selected: PasskeyRelayServer) {
        if (saving || selected == server) return
        // Block scans immediately. The committed preference emits a new selection.
        saving = true
        save(selected).invokeOnCompletion { cause ->
            if (cause != null) saving = false
        }
    }
}

/** Keep the preference separate from the wizard step so changing it never restarts the page. */
@Composable
internal fun rememberHybridRelay(): State<HybridRelaySelection?> {
    val koin = currentKoinScope()
    val getRelay = koin.get<GetPasskeyRelayServer>()
    val putRelay = koin.get<PutPasskeyRelayServer>()
    return rememberScreenState<HybridRelaySelection?>(
        key = "passkey_hybrid_relay",
        initial = null,
        args = arrayOf(getRelay, putRelay),
    ) {
        getRelay().map { server ->
            HybridRelaySelection(server) { selected ->
                putRelay(selected).launchIn(appScope)
            }
        }
    }
}
