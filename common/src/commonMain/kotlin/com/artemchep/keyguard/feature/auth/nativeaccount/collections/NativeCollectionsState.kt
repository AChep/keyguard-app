package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList

/** Every collection of a shareable native account that this device's person can read. */
@Immutable
data class NativeCollectionsState(
    val groups: ImmutableList<Group>,
    /** Says that there is no collection; null where there are some. */
    val emptyText: String?,
    /** Makes a collection; null for a guest, and where this version of the app is too old. */
    val onCreate: (() -> Unit)?,
) {
    /** The collections of one kind: for the owner by who can read them, for a guest by what they may do. */
    @Immutable
    data class Group(
        val id: String,
        val title: String,
        val rows: ImmutableList<NativeCollectionRowState>,
    )
}
