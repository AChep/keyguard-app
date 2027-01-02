package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.feature.auth.nativeaccount.conflicts.NativeConflictsScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.conflicts.produceNativeConflictsState
import com.artemchep.keyguard.feature.navigation.NavigationRouter
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.twopane.TwoPaneNavigationContent
import com.artemchep.keyguard.ui.screenMaxWidthCompact

internal data class NativeItemsRoute(
    val accountId: String,
    val kind: Kind = Kind.Waiting,
) : Route {
    enum class Kind { Waiting, Conflicts }

    @Composable
    override fun Content() {
        val initial = remember(accountId, kind) { ListRoute(accountId, kind) }
        NavigationRouter(id = ROUTER_NAME, initial = initial) { backStack ->
            TwoPaneNavigationContent(backStack, detailPaneMaxWidth = screenMaxWidthCompact)
        }
    }

    private data class ListRoute(
        val accountId: String,
        val kind: Kind,
    ) : Route {
        @Composable
        override fun Content() {
            when (kind) {
                Kind.Waiting -> NativeWaitingScreen(produceNativeWaitingState(accountId))
                Kind.Conflicts -> NativeConflictsScreen(produceNativeConflictsState(accountId))
            }
        }
    }

    companion object {
        const val ROUTER_NAME = "native_waiting"
    }
}
