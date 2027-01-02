package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.NavigationRouter
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.twopane.TwoPaneNavigationContent
import com.artemchep.keyguard.ui.screenMaxWidthCompact

internal fun RememberStateFlowScope.nativeTransferAction(
    accountId: String,
    local: Id,
    device: Id,
    kind: NativeTransferRoute.Kind,
): () -> Unit = {
    navigate(NavigationIntent.NavigateToRoute(NativeTransferRoute(accountId, local, device, kind)))
}

internal data class NativeTransferRoute(
    val accountId: String,
    val local: Id,
    val device: Id,
    val kind: Kind,
) : Route {
    enum class Kind { Sending, Limits }

    override fun toString() = "NativeTransferRoute($kind)"

    @Composable
    override fun Content() {
        when (kind) {
            Kind.Sending -> {
                val initial = remember(this) { SendingList(this) }
                NavigationRouter(id = ROUTER_NAME, initial = initial) { backStack ->
                    TwoPaneNavigationContent(backStack, detailPaneMaxWidth = screenMaxWidthCompact)
                }
            }

            Kind.Limits -> NativeTransferScreen(kind, produceNativeTransferState(this))
        }
    }

    private class SendingList(val route: NativeTransferRoute) : Route {
        @Composable
        override fun Content() {
            NativeTransferScreen(route.kind, produceNativeTransferState(route))
        }
    }

    companion object {
        const val ROUTER_NAME = "native_sending"
    }
}
