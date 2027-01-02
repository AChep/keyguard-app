package com.artemchep.keyguard.feature.auth.nativeaccount.history

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryItem

internal data class NativeHistoryRoute(
    val item: NativeHistoryItem,
    private val sessionId: String,
) : Route {
    /** A restored navigation entry cannot carry a verification across a vault lock. */
    fun belongsTo(currentSessionId: String?): Boolean = currentSessionId == sessionId

    override fun toString() = "NativeHistoryRoute([redacted])"

    @Composable
    override fun Content() {
        NativeHistoryContent(produceNativeHistoryState(this))
    }
}
