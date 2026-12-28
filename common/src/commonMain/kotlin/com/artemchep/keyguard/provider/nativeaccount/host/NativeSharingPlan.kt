package com.artemchep.keyguard.provider.nativeaccount.host

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore

private const val MAX_COLLECTIONS = 256

/** What access is given to, or for: the user picks the other side, one row each. */
sealed interface NativeSharingSubject {
    /** A collection the same approval makes: one row for each active guest. */
    data object NewCollection : NativeSharingSubject

    /** The guest [person]: one row for each collection. */
    data class Guest(val person: Id) : NativeSharingSubject

    /** The collection [collection], which exists: one row for each active guest. */
    data class Collection(val collection: Id) : NativeSharingSubject
}

/**
 * The rows the user picks from to give access, as they are now.
 *
 * @property subjectName the name of the guest or of the collection that [subject] is, where the
 * device has one; a new collection has none yet.
 * @property rows the guests, or the collections, by id, each with the access it has now.
 * @property full the account has as many collections as it may: no new one is made.
 */
data class NativeSharingOptions(
    val accountId: String,
    val device: Id,
    val subject: NativeSharingSubject,
    val subjectName: String?,
    val rows: List<Row>,
    val full: Boolean = false,
) {
    /** The guest who is given access to collections; null where the rows are guests. */
    val guest: Id? get() = (subject as? NativeSharingSubject.Guest)?.person

    /** The name of [guest]. */
    val guestName: String? get() = subjectName.takeIf { guest != null }

    data class Row(
        val id: Id,
        val name: String?,
        val access: AccessLevel? = null,
        val grants: Set<Id> = emptySet(),
    ) {
        fun allows(level: GrantLevel): Boolean = when (access) {
            null -> true
            AccessLevel.View -> level == GrantLevel.Edit
            else -> false
        }
    }

    fun plan(
        name: String?,
        selected: Map<Id, GrantLevel>,
    ): NativeSharingPlan {
        // Only a new collection is named here, and only it may be shared with nobody.
        val complete = when (subject) {
            NativeSharingSubject.NewCollection -> !full && !name.isNullOrBlank()
            is NativeSharingSubject.Guest, is NativeSharingSubject.Collection -> name == null && selected.isNotEmpty()
        }
        require(complete)
        val targets = rows.filter { it.id in selected }
        require(targets.size == selected.size && targets.all { it.allows(selected.getValue(it.id)) })
        return NativeSharingPlan(copy(rows = targets), name, selected.toMap())
    }
}

class NativeSharingPlan internal constructor(
    val reviewed: NativeSharingOptions,
    val name: String?,
    val selected: Map<Id, GrantLevel>,
) {
    internal fun current(
        database: Database,
        store: NativeAccountStore,
    ): Boolean {
        val now = store.sharingOptions(database, reviewed.subject) ?: return false
        return now.copy(rows = now.rows.filter { it.id in selected }) == reviewed
    }
}

/**
 * The rows to give access to [subject] from. Null where this device may not give any, or where
 * the guest is not active or the collection does not exist.
 */
@Suppress("ReturnCount") // Not the host's active device, or the subject is not there.
internal fun NativeAccountStore.sharingOptions(
    database: Database,
    subject: NativeSharingSubject,
): NativeSharingOptions? {
    val local = device
    val owner = account.type == AccountType.Shareable && person == account.host
    val active = !isBelowMinimum() && !isStopped()
    if (local == null || !owner || !active) return null
    val state = giverState().state
    val guests = state.people.filter { (id, isActive) -> isActive && id != person }.keys
    val (name, rows) = when (subject) {
        NativeSharingSubject.NewCollection -> null to guests.map { NativeSharingOptions.Row(it, personName(it)) }

        is NativeSharingSubject.Guest -> {
            if (subject.person !in guests) return null
            val grants = state.liveGrants { it.person == subject.person }.groupBy { it.collection }
            personName(subject.person) to state.collections.map { id ->
                val name = collectionName(database, id)
                NativeSharingOptions.Row(id, name, state.accessOf(subject.person, id), grants[id].ids())
            }
        }

        is NativeSharingSubject.Collection -> {
            if (subject.collection !in state.collections) return null
            val grants = state.liveGrants { it.collection == subject.collection }.groupBy { it.person }
            collectionName(database, subject.collection) to guests.map { id ->
                NativeSharingOptions.Row(id, personName(id), state.accessOf(id, subject.collection), grants[id].ids())
            }
        }
    }
    return NativeSharingOptions(
        accountId = accountId,
        device = local,
        subject = subject,
        subjectName = name,
        rows = rows.sortedBy { it.id },
        full = subject == NativeSharingSubject.NewCollection && state.collections.size >= MAX_COLLECTIONS,
    )
}

/** The grants that no `revoke` names, of those [matches] takes, by id. */
internal fun AccountState.liveGrants(matches: (Grant) -> Boolean): List<Grant> =
    countingOf<Grant>().filter { matches(it) && it.id !in revoked }.sortedBy { it.id }

private fun List<Grant>?.ids(): Set<Id> = orEmpty().mapTo(HashSet()) { it.id }

/** The name of [collection] on this device; null where it has none. */
internal fun NativeAccountStore.collectionName(
    database: Database,
    collection: Id,
): String? = database.collectionQueries.getByCollectionId(collection.toString()).executeAsOneOrNull()
    ?.takeIf { it.accountId == accountId }?.data_?.name
