package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePersonName
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativePersonAvatar
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_collection_not_on_device
import com.artemchep.keyguard.res.native_collection_only_you
import com.artemchep.keyguard.res.native_people_count_plural
import com.artemchep.keyguard.res.tag_items_count_plural
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

/** A collection of a shareable native account in a list. */
@Immutable
data class NativeCollectionRowState(
    val id: String,
    val name: String,
    /** How many items it holds, and what a guest may do in it: "8 items · Can edit". */
    val text: String,
    /** Everyone who can read it; empty where nobody else can. */
    val readers: ImmutableList<NativePersonAvatar>,
    /** Who can read it, in words: "3 people", or "Only you"; null where the list's heading says it. */
    val readersText: String?,
    /** Opens the collection's screen. */
    val onClick: () -> Unit,
)

/**
 * The row of the [collection] of the account [accountId]. The text of [grouped] rows leaves out
 * what their heading says: a guest's level, and that only the owner can read a collection.
 */
internal suspend fun RememberStateFlowScope.nativeCollectionRow(
    accountId: String,
    collection: NativeReadCollection,
    grouped: Boolean = false,
): NativeCollectionRowState {
    val items = nativeCollectionItemsText(collection)
    val level = collection.ownLevel
        .takeUnless { grouped || it == NativeCollectionLevel.Owner }
    return NativeCollectionRowState(
        id = collection.id.toString(),
        name = collection.name,
        text = if (level == null) {
            items
        } else {
            translate(Res.string.generic_detail_pair, items, translate(level.title))
        },
        readers = if (collection.shared) nativeReaderAvatars(collection.readers) else persistentListOf(),
        readersText = nativeReadersText(collection.readers.size)
            .takeIf { collection.shared || !grouped },
        onClick = {
            val route = NativeCollectionRoute(accountId, collection.id.toString())
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
}

/** How many items the [collection] holds, or that it has not arrived. */
internal suspend fun RememberStateFlowScope.nativeCollectionItemsText(collection: NativeReadCollection): String {
    val items = collection.items
        ?: return translate(Res.string.native_collection_not_on_device)
    return translate(Res.plurals.tag_items_count_plural, items, items)
}

/** How many people can read a collection, this device's person included; or that nobody else can. */
internal suspend fun RememberStateFlowScope.nativeReadersText(count: Int): String = if (count > 1) {
    translate(Res.plurals.native_people_count_plural, count, count)
} else {
    translate(Res.string.native_collection_only_you)
}

internal suspend fun RememberStateFlowScope.nativeReaderAvatars(
    readers: List<NativeCollectionReader>,
): ImmutableList<NativePersonAvatar> = readers
    .map { reader -> nativePersonAvatar(reader.person, nativePersonName(reader.person)) }
    .toPersistentList()
