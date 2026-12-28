package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/** A collection of a shareable native account: how many items it holds, and who can read it. */
@Immutable
data class NativeCollectionState(
    val name: String,
    /** How many people can read it: "3 people have access", or "Only you have access". */
    val title: String,
    /** How many items it holds, or that it has not arrived on this device. */
    val itemsText: String,
    /** Opens the vault with the collection's items; null where it has not arrived. */
    val onItems: (() -> Unit)?,
    /** Everyone who can read it: this device's person first, then the others by name. */
    val people: ImmutableList<Person>,
    /** The button beside the avatars, which gives others access, or invites a person; null for none. */
    val onGiveAccess: FlatItemAction? = null,
    /** The menu of the screen: renaming and deleting the collection. */
    val actions: ImmutableList<ContextItem> = persistentListOf(),
    /** A change is under way: the button and every menu are off until it ends. */
    val busy: Boolean = false,
) {
    /** Someone else can read it too. */
    val shared: Boolean get() = people.size > 1

    @Immutable
    data class Person(
        val id: String,
        val name: String,
        val avatar: NativePersonAvatar,
        /** "You" on this device's person; null on the others. */
        val badge: String?,
        /** What they may do: "Owner", "Can edit" or "Can view"; or that this waits for a sync to change. */
        val level: String,
        /** What their access can change to, as a menu of the row; empty where it is only text. */
        val levels: ImmutableList<ContextItem> = persistentListOf(),
    )
}
