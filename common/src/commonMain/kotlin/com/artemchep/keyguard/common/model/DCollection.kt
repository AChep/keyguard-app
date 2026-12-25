package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.feature.home.vault.search.sort.AlphabeticalSort
import kotlin.time.Instant

data class DCollection(
    val id: String,
    val externalId: String?,
    val organizationId: String?,
    val accountId: String,
    val revisionDate: Instant,
    val name: String,
    val readOnly: Boolean,
    val hidePasswords: Boolean,
    /**
     * The one collection of a private vault: it holds the permissions of the vault's items
     * and is never shown or offered.
     */
    val hidden: Boolean = false,
    /**
     * The revision of the collection's row as it was read: a native account's
     * save is handed back where the row was written since. 0 for the other account types.
     */
    val revision: Long = 0L,
) : HasAccountId, Comparable<DCollection> {
    companion object;

    override fun accountId(): String = accountId

    override fun compareTo(other: DCollection): Int {
        return AlphabeticalSort.compareStr(name, other.name)
    }
}

/**
 * Whether a collection of [organizationId] is [DCollection.hidden]: one of no organization.
 * Only a private native vault's collection has none: a Bitwarden collection always belongs
 * to an organization, a shared native vault's to the vault's own, and KeePass has no
 * collections.
 */
fun isCollectionHidden(organizationId: String?): Boolean = organizationId == null

/**
 * The ids of the collections of the item that show. An item's collections belong to its
 * organization, so an item of no organization has none that shows: a private vault's item
 * is in its [DCollection.hidden] one. What the item may do reads all of
 * [DSecret.collectionIds].
 */
val DSecret.shownCollectionIds: Set<String>
    get() = if (isCollectionHidden(organizationId)) emptySet() else collectionIds

/**
 * Whether the collections hide the password of the item, as the vault hides
 * it: the item is in one of [collections] at least, and all of those hide
 * passwords.
 */
fun DSecret.isPasswordHidden(collections: List<DCollection>): Boolean {
    val applicable = collections.filter { it.accountId == accountId && it.id in collectionIds }
    return applicable.isNotEmpty() && applicable.all { it.hidePasswords }
}
