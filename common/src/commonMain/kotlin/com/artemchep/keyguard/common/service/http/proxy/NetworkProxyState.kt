package com.artemchep.keyguard.common.service.http.proxy

import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.service.session.NetworkProxySessionAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * The proxy of the app's HTTP traffic: the network proxy setting of the
 * unlocked vault, or the platform's proxy settings while it is locked.
 *
 * The setting is stored in the vault, so it is known only after an unlock.
 * [current] waits for the setting of a new session, so a request sent right
 * after an unlock never bypasses the proxy.
 */
class NetworkProxyState(
    /** The current session; it is published before any vault work starts. */
    private val sessions: StateFlow<MasterSession?>,
    private val sessionAccess: NetworkProxySessionAccess,
    scope: CoroutineScope,
) {
    private sealed interface Value {
        data object Locked : Value

        data class Unlocked(
            val sessionId: String,
            /** `null` for the platform's proxy settings. */
            val config: NetworkProxyConfig?,
        ) : Value
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val value: StateFlow<Value?> = sessions
        .flatMapLatest { session ->
            val key = session as? MasterSession.Key
                ?: return@flatMapLatest flowOf(Value.Locked)
            // A retired session has no setting to wait for: the
            // requests that wait for it time out.
            val getNetworkProxy = sessionAccess(key)
                ?: return@flatMapLatest emptyFlow()
            getNetworkProxy()
                .map { config ->
                    Value.Unlocked(
                        sessionId = key.session.id,
                        config = config.takeIf { it.mode != NetworkProxyConfig.Mode.SYSTEM },
                    )
                }
                // The vault closes its database on lock.
                .catch { }
        }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** [current], each time it changes. */
    val changes: Flow<NetworkProxyConfig?> = value
        .filterNotNull()
        .map { (it as? Value.Unlocked)?.config }
        .distinctUntilChanged()

    /**
     * The proxy that overrides the platform's proxy settings; `null` while
     * the vault is locked, or in the [NetworkProxyConfig.Mode.SYSTEM] mode.
     * Right after an unlock, suspends until the setting of the new session
     * is loaded; if the session ends first, follows the one after it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun current(): NetworkProxyConfig? = sessions
        .flatMapLatest { session ->
            val sessionId = (session as? MasterSession.Key)?.session?.id
                ?: return@flatMapLatest flowOf(null)
            value
                .filterIsInstance<Value.Unlocked>()
                .filter { it.sessionId == sessionId }
                .map { it.config }
        }
        .first()
}
