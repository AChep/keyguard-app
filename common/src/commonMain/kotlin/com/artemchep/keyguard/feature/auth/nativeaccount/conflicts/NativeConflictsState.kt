package com.artemchep.keyguard.feature.auth.nativeaccount.conflicts

import com.artemchep.keyguard.common.model.DSecret
import kotlinx.collections.immutable.ImmutableList

internal sealed interface NativeConflictsState {
    data object Loading : NativeConflictsState

    data object Restricted : NativeConflictsState

    data object Empty : NativeConflictsState

    data class Failed(val retry: () -> Unit) : NativeConflictsState

    data class Ready(val items: ImmutableList<Row>) : NativeConflictsState

    data class Row(
        val id: String,
        val collectionId: String,
        val title: String,
        val collection: String?,
        val type: DSecret.Type,
        val fields: Int,
        val viewOnly: Boolean,
        val onClick: () -> Unit,
    ) {
        override fun toString() = "NativeConflictsState.Row([redacted])"
    }
}
