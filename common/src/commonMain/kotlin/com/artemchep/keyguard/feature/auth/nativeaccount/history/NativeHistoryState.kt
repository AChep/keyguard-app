package com.artemchep.keyguard.feature.auth.nativeaccount.history

import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar

internal sealed interface NativeHistoryState {
    data object Loading : NativeHistoryState

    data object Restricted : NativeHistoryState

    class Failed(val retry: () -> Unit) : NativeHistoryState

    class Content(
        val title: String,
        val collection: String?,
        val partial: Boolean,
        val days: List<Day>,
        val more: More? = null,
    ) : NativeHistoryState

    sealed interface More {
        class Ready(val load: () -> Unit) : More

        data object Loading : More

        class Failed(val retry: () -> Unit) : More
    }

    class Day(
        val id: String,
        val date: String,
        val rows: List<Row>,
    )

    class Row(
        val id: String,
        val actor: String,
        val avatar: NativePersonAvatar?,
        val active: Boolean,
        val device: String,
        val personal: Boolean,
        val received: String,
        val edited: String,
        val summary: String,
        val details: List<String>,
    )
}
