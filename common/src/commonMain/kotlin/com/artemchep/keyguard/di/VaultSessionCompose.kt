@file:OptIn(org.koin.core.annotation.KoinDelicateAPI::class, org.koin.core.annotation.KoinExperimentalAPI::class)

package com.artemchep.keyguard.di

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.Remeasurement
import androidx.compose.ui.layout.RemeasurementModifier
import androidx.compose.ui.layout.SubcomposeLayout
import com.artemchep.keyguard.common.service.vault.VaultSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.scope.UnboundKoinScope
import org.koin.core.scope.Scope

val LocalVaultSessionId = staticCompositionLocalOf<String?> { null }

/**
 * Owns the unlocked UI in a single slot so retirement can dispose it even when
 * the window has stopped delivering frames. The session owner stops services
 * immediately and limits the lifetime of the UI's scope to [VAULT_SESSION_HOLD_LIMIT].
 */
@Composable
fun VaultSessionContent(session: VaultSession, content: @Composable () -> Unit) {
    VaultSessionProvider(session) {
        val handle = remember { SessionRemeasurement() }
        val scope = rememberCoroutineScope()
        DisposableEffect(session) {
            // A hidden window may receive input before it renders another frame.
            // Dispatch outside the current layout pass, independently of frame delivery.
            val job = scope.launch(Dispatchers.Main) {
                session.active.first { !it }
                handle.remeasurement?.forceRemeasure()
            }
            onDispose { job.cancel() }
        }

        // Keep the slot's identity stable across remeasurements.
        val slot: @Composable () -> Unit = {
            Box(propagateMinConstraints = true) { content() }
        }
        SubcomposeLayout(modifier = handle) { constraints ->
            if (session.active.value) {
                val child = subcompose(Unit, slot).single().measure(constraints)
                layout(child.width, child.height) { child.place(0, 0) }
            } else {
                // Omitting the slot disposes its subcomposition, including independently
                // remeasurable descendants that could otherwise access a closed scope.
                layout(constraints.minWidth, constraints.minHeight) {}
            }
        }
    }
}

private class SessionRemeasurement : RemeasurementModifier {
    var remeasurement: Remeasurement? = null
        private set

    override fun onRemeasurementAvailable(remeasurement: Remeasurement) {
        this.remeasurement = remeasurement
    }
}

@Composable
internal fun VaultSessionProvider(
    session: VaultSession,
    content: @Composable () -> Unit,
) {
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
