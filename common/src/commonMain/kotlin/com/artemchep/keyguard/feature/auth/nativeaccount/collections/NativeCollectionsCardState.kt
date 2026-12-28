package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList

/** The collections of a shareable native account on its screen. */
@Immutable
sealed interface NativeCollectionsCardState {
    /** This device's person can read some collections. */
    @Immutable
    data class Content(
        /** How many there are: "3 collections". */
        val title: String,
        /** All of them, or the first few by name. */
        val rows: ImmutableList<NativeCollectionRowState>,
        /** Makes a collection; null for a guest, and where this version of the app is too old. */
        val onCreate: (() -> Unit)?,
        /** Opens the full list; null where [rows] has every collection. */
        val onShowAll: (() -> Unit)?,
    ) : NativeCollectionsCardState

    /** The owner has no collection yet, and can make one. */
    @Immutable
    data class Create(val onCreate: () -> Unit) : NativeCollectionsCardState

    /** There is no collection, and this device's person cannot make one. */
    @Immutable
    data class Empty(val text: String) : NativeCollectionsCardState
}
