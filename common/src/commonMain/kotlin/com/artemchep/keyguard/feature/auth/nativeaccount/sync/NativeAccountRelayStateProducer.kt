package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.keyguard.translateKeyguardRelayName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTokenFlow
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.link.NativeRelayStorage
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope

/** The account fixes the relay at pairing. Storage is a preference of this device. */
@Composable
internal fun produceNativeAccountRelayState(accountId: String): Loadable<NativeAccountRelayState> {
    val scope = currentKoinScope()
    val db = scope.get<VaultDatabaseManager>()
    val storage = scope.get<NativeRelayStorage>()
    return produceScreenState(
        initial = Loadable.Loading,
        key = "native_account_relay:$accountId",
        args = arrayOf(accountId, db, storage),
    ) {
        db.nativeTokenFlow(accountId).map { token ->
            if (token == null) return@map Loadable.Loading
            Loadable.Ok(
                NativeAccountRelayState(
                    name = nativeRelayName(token),
                    storage = SwitchFieldModel(
                        checked = token.relayStorage,
                        onChange = { on -> appScope.launch { storage.set(accountId, on) } },
                    ),
                ),
            )
        }
    }
}

internal suspend fun TranslatorScope.nativeRelayName(token: NativeAccountToken): String =
    translateKeyguardRelayName(P2pNetwork(relayUrl = token.relayUrl, iceUrl = token.iceUrl))
