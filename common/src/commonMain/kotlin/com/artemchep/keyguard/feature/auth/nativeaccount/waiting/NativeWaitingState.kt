package com.artemchep.keyguard.feature.auth.nativeaccount.waiting

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.feature.sync.problemMessage
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.syncstatus_issue_retry_text
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.StringResource

internal sealed interface NativeWaitingState {
    data object Loading : NativeWaitingState

    data object Restricted : NativeWaitingState

    data object Empty : NativeWaitingState

    data class Failed(val retry: () -> Unit) : NativeWaitingState

    data class Ready(
        val missing: ImmutableList<Row>,
        val earlier: ImmutableList<Row>,
        val other: Boolean,
        val privateChanges: Boolean,
        val afterSync: Boolean,
        val onSyncNow: (() -> Unit)?,
        val failure: SyncFailureCause? = null,
    ) : NativeWaitingState {
        val unnamedOnly: Boolean get() = missing.isEmpty() && earlier.isEmpty()
    }

    data class Row(
        val id: String,
        val title: String,
        val collection: String?,
        val type: DSecret.Type,
        val collectionId: String? = null,
        val onClick: () -> Unit,
    ) {
        override fun toString() = "NativeWaitingState.Row([redacted])"
    }
}

internal val SyncFailureCause.waitingMessage: StringResource
    get() = problemMessage() ?: Res.string.syncstatus_issue_retry_text
