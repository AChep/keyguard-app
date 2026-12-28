package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeCollectionId
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePeopleInOrder
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_grant_level_edit
import com.artemchep.keyguard.res.native_grant_level_view
import com.artemchep.keyguard.res.native_person_owner
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource

/** What a person may do in a collection they can read. */
internal enum class NativeCollectionLevel(val title: StringResource) {
    Owner(Res.string.native_person_owner),
    Edit(Res.string.native_grant_level_edit),
    View(Res.string.native_grant_level_view),
}

/** A [person] who can read a collection, with the highest [level] they have in it. */
internal data class NativeCollectionReader(
    val person: NativePerson,
    val level: NativeCollectionLevel,
)

/** A collection this device's person can read, and everyone who can. */
internal data class NativeReadCollection(
    val id: Id,
    /** The collection as the vault lists it. */
    val row: DCollection,
    /** Null where the collection has not arrived on this device yet. */
    val items: Int?,
    /** This device's person first, then the others by name. */
    val readers: List<NativeCollectionReader>,
) {
    val name: String get() = row.name

    /** Someone else can read it too. */
    val shared: Boolean get() = readers.size > 1

    /** Its name has arrived on this device: until then it shows by its [shortId]. */
    val named: Boolean get() = name != shortId(id)

    /** What this device's person may do in it. */
    val ownLevel: NativeCollectionLevel get() = readers.first { it.person.isOwn }.level
}

/** The collections of a shareable native account that this device's person can read. */
internal data class NativeCollectionsNow(
    /** This is an active device of the account: another one reads no collection. */
    val active: Boolean,
    /** This device's person owns the account. */
    val owner: Boolean,
    /** This version of the app is too old to change the account. */
    val tooOld: Boolean,
    val people: List<NativePerson>,
    /** By name, then by id. */
    val collections: List<NativeReadCollection>,
) {
    /** This device signs what the owner decides: who can read a collection, a new one, and that one is deleted. */
    val signs: Boolean get() = active && owner && !tooOld

    companion object {
        /** The account is not there, or is a private one. */
        val None = NativeCollectionsNow(
            active = false,
            owner = false,
            tooOld = false,
            people = emptyList(),
            collections = emptyList(),
        )
    }
}

/**
 * The [people] who can read the [collection], each once, at the highest level they have now: the
 * owner always, and each active guest with a grant that was not revoked.
 */
internal fun nativeCollectionReaders(
    collection: Id,
    people: List<NativePerson>,
): List<NativeCollectionReader> = nativePeopleInOrder(people).mapNotNull { person ->
    nativeCollectionLevel(collection, person)?.let { NativeCollectionReader(person, it) }
}

/** What the [person] may do in the [collection] now; null where they cannot read it. */
internal fun nativeCollectionLevel(
    collection: Id,
    person: NativePerson,
): NativeCollectionLevel? {
    val levels = person.grants
        .filter { it.live && it.collection == collection }
        .map { it.level }
    return when {
        !person.active -> null
        person.isHost -> NativeCollectionLevel.Owner
        GrantLevel.Edit in levels -> NativeCollectionLevel.Edit
        GrantLevel.View in levels -> NativeCollectionLevel.View
        else -> null
    }
}

/**
 * The collections of one account that this device's person can read, by its [collections] rows, the
 * [people] it knows, and how many [items] each row holds. A kept copy is not one of them, nor is a
 * private vault's one collection. A collection that has not arrived has neither a name nor an item.
 */
internal fun nativeReadCollections(
    people: List<NativePerson>,
    collections: List<DCollection>,
    items: Map<String, Int>,
): List<NativeReadCollection> = collections
    .filterNot { it.hidden }
    .sortedWith(StringComparatorIgnoreCase<DCollection> { it.name }.thenBy { it.id })
    .mapNotNull { row ->
        val id = nativeCollectionId(row.id)
            ?: return@mapNotNull null
        val readers = nativeCollectionReaders(id, people)
        // The people and the rows change one after the other where access ends.
        if (readers.none { it.person.isOwn }) return@mapNotNull null
        val count = items[row.id] ?: 0
        NativeReadCollection(
            id = id,
            row = row,
            items = count.takeUnless { it == 0 && row.name == shortId(id) },
            readers = readers,
        )
    }

/** The items a screen counts of each collection of the account [accountId], by the collection row's id. */
internal fun nativeCollectionItems(
    accountId: String,
    ciphers: List<DSecret>,
): Map<String, Int> = ciphers
    .asSequence()
    .filter { it.accountId == accountId && it.deletedDate == null }
    .flatMap { it.collectionIds }
    .groupingBy { it }
    .eachCount()

/**
 * [NativeCollectionsNow] of the account [accountId], as its token, its [people], its [collections]
 * and their [ciphers] change; null until the people are read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun nativeCollectionsNowFlow(
    accountId: String,
    tokenFlow: Flow<NativeAccountToken?>,
    people: Flow<NativePeopleNow>,
    collections: Flow<List<DCollection>>,
    ciphers: Flow<List<DSecret>>,
): Flow<NativeCollectionsNow?> = tokenFlow
    .map { token -> token?.type == NativeAccountToken.Type.Shareable }
    .distinctUntilChanged()
    .flatMapLatest { shareable ->
        if (!shareable) return@flatMapLatest flowOf(NativeCollectionsNow.None)
        combine(
            people,
            collections
                .map { list -> list.filter { it.accountId == accountId } }
                .distinctUntilChanged(),
            ciphers
                .map { list -> nativeCollectionItems(accountId, list) }
                .distinctUntilChanged(),
        ) { now, rows, items -> nativeCollectionsNow(now, rows, items) }
    }
    .distinctUntilChanged()

private fun nativeCollectionsNow(
    now: NativePeopleNow,
    rows: List<DCollection>,
    items: Map<String, Int>,
): NativeCollectionsNow? {
    val own = now.people.firstOrNull { it.isOwn }
    val device = now.thisDevice
    if (own == null || device == null) return null
    val active = own.active && !device.stopped
    return NativeCollectionsNow(
        active = active,
        owner = own.isHost,
        tooOld = device.belowMinimum,
        people = now.people,
        collections = if (active) nativeReadCollections(now.people, rows, items) else emptyList(),
    )
}
