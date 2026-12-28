@file:OptIn(org.koin.core.annotation.KoinDelicateAPI::class, org.koin.core.annotation.KoinExperimentalAPI::class)

package com.artemchep.keyguard.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.artemchep.keyguard.common.service.vault.VaultSession
import org.koin.compose.scope.UnboundKoinScope
import org.koin.core.scope.Scope

val LocalVaultSessionId = staticCompositionLocalOf<String?> { null }

/**
 * The session owner, not a window or screen, controls the scope's lifetime. The content only
 * delays closing it until it is gone, at most for [VAULT_SESSION_HOLD_LIMIT], because a layout
 * pass can compose the content of a `BoxWithConstraints` or a lazy list after the session is
 * closed and before it is removed.
 */
@Composable
fun VaultSessionContent(session: VaultSession, content: @Composable () -> Unit) {
    val active by session.active.collectAsState()
    // Read the current value as well: the collected one can lag behind,
    // and the container of a retired session may already be closed.
    if (!active || !session.active.value) return
    key(session.id) {
        val hold = remember { session.hold() }
        if (hold != null) {
            CompositionLocalProvider(LocalVaultSessionId provides session.id) {
                UnboundKoinScope(hold.scope, content = content)
            }
        }
    }
}

/** Released when the composition that remembers it leaves, see [VaultSession.hold]. */
internal class VaultSessionHold(val scope: Scope, private val release: () -> Unit) : RememberObserver {
    override fun onRemembered() = Unit

    override fun onForgotten() = release()

    override fun onAbandoned() = release()
}
