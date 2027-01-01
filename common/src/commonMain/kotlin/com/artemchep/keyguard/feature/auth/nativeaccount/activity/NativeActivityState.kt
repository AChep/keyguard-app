package com.artemchep.keyguard.feature.auth.nativeaccount.activity

import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar

internal sealed interface NativeActivityState {
    data object Loading : NativeActivityState

    class Failed(val retry: () -> Unit) : NativeActivityState

    class Content(
        val days: List<Day>,
        val more: (() -> Unit)? = null,
    ) : NativeActivityState

    class Day(
        val date: String,
        val rows: List<Row>,
    )

    class Row(
        val id: String,
        val actor: String,
        val time: String,
        val description: String,
        val icon: ImageVector,
        val avatar: NativePersonAvatar? = null,
        val active: Boolean = true,
        val deviceId: String? = null,
    )
}
