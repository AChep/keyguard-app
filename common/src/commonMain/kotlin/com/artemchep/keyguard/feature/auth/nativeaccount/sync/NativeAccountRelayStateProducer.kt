package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.translateKeyguardRelayName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTokenFlow
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import com.artemchep.keyguard.provider.nativeaccount.link.relayNetwork
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeAccountRelayState(accountId: String): Loadable<NativeAccountRelayState> {
    val scope = currentKoinScope()
    val db = scope.get<VaultDatabaseManager>()
    val storage = scope.get<NativeRelayStorage>()
    val device = scope.get<GetAppLinkThisDevice>()
    return produceScreenState(
        initial = Loadable.Loading,
        key = "native_account_relay:$accountId",
        args = arrayOf(accountId, db, storage, device),
    ) {
        val token = db.nativeTokenFlow(accountId).first() ?: return@produceScreenState flowOf(Loadable.Loading)
        nativeAccountRelayStateProducer(token.relayNetwork(), device) { network ->
            check(storage.set(accountId, network))
        }
    }
}

@Composable
internal fun produceDraftRelayState(
    initial: () -> P2pNetwork,
    onSave: (P2pNetwork) -> Unit,
): Loadable<NativeAccountRelayState> {
    val device = currentKoinScope().get<GetAppLinkThisDevice>()
    return produceScreenState(
        initial = Loadable.Loading,
        key = "native_account_add_relay",
        args = arrayOf(initial, onSave, device),
    ) {
        nativeAccountRelayStateProducer(initial(), device) { network -> onSave(network) }
    }
}

internal fun RememberStateFlowScope.nativeAccountRelayStateProducer(
    initial: P2pNetwork,
    device: GetAppLinkThisDevice,
    save: suspend (P2pNetwork) -> Unit,
): Flow<Loadable<NativeAccountRelayState>> {
    val executor = screenExecutor()
    return combine(nativeRelayFlow(initial), executor.isExecutingFlow) { relay, saving ->
        val network = relay.networkOrNull()
        val onSave: (() -> Unit)? = if (network != null && network != initial && !saving) {
            {
                executor.execute(
                    ioEffect {
                        save(network)
                        navigatePopSelf()
                    },
                )
            }
        } else {
            null
        }
        Loadable.Ok(
            NativeAccountRelayState(
                network = relay.state,
                onCopyRelay = onClick { relay.state.copyRelayFrom(device) }.takeUnless { saving },
                onSave = onSave,
            ),
        )
    }
}

internal suspend fun TranslatorScope.nativeRelayName(token: NativeAccountToken): String =
    translateKeyguardRelayName(token.relayNetwork())
