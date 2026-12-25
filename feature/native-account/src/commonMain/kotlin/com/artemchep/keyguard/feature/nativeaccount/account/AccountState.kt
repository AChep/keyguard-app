package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement

/** What a person may do with a collection, from the lowest. */
enum class AccessLevel {
    View,
    Edit,

    /** The host, who has everything. */
    Host,
}

/**
 * A device: whose it is, and whether it is active.
 *
 * @property person the person whose `deviceAdd` made it.
 */
data class DeviceStanding(
    val person: Id,
    val active: Boolean,
)

/** A person's access to a collection, the key of [AccountState.access]. */
data class PersonInCollection(
    val person: Id,
    val collection: Id,
)

/**
 * The state of an account, read off the statements a device holds that count, in any order.
 *
 * @property counting the statements that count, by id.
 * @property people every person, to whether they are active.
 * @property devices every device, by its `deviceAdd`.
 * @property access what each active person may do with each collection that exists.
 * @property created the collections a `create` made.
 * @property deleted the collections a `collectionDelete` names.
 * @property collections the collections that exist: made and not deleted.
 * @property revoked the grants a `revoke` names.
 * @property purged the items a `purge` deleted for good.
 * @property minimumVersion the account's minimum version: the highest
 * `version` among `genesis` and every `settings` that counts.
 * @property belowMinimum this build is below the minimum: [minimumVersion] is above what it
 * implements ([IMPLEMENTED_VERSION]). Such a build neither writes nor serves, and shows what it
 * holds read-only: it still takes what it can read, and its own removal.
 */
class AccountState private constructor(
    val counting: Map<Id, Statement>,
    val people: Map<Id, Boolean>,
    internal val removedPeople: Set<Id>,
    val devices: Map<Id, DeviceStanding>,
    val access: Map<PersonInCollection, AccessLevel>,
    val created: Set<Id>,
    val deleted: Set<Id>,
    val collections: Set<Id>,
    val revoked: Set<Id>,
    val purged: Set<ItemKey>,
    val minimumVersion: ULong,
    val belowMinimum: Boolean,
) {
    /** `true` if [device] is an active device by this state. A device that is not has stopped. */
    fun isActive(device: Id?): Boolean = devices[device]?.active == true

    /** `true` if [device] is, by this state, an active device of [person]. */
    fun isActiveDeviceOf(
        device: Id?,
        person: Id,
    ): Boolean = devices[device]?.let { it.active && it.person == person } == true

    /** What [person] may do with [collection]; null if nothing. */
    fun accessOf(
        person: Id,
        collection: Id?,
    ): AccessLevel? = collection?.let { access[PersonInCollection(person, it)] }

    /** The access decision counts immediately. Evidence is required to judge historical edits. */
    val pendingCuts: List<CarriesCutOffs> = counting.values.filterIsInstance<CarriesCutOffs>()
        .filter { it.pages != null }

    /** The statements that count of type [T]. */
    inline fun <reified T : Statement> countingOf(): List<T> = counting.values.filterIsInstance<T>()

    companion object {
        /** The state of the statements [holdings] keeps, on this build. */
        fun of(holdings: Holdings): AccountState = of(holdings, IMPLEMENTED_VERSION)

        /**
         * The state of the statements [holdings] keeps, on a build that implements
         * [implemented]: a test plays a later build with it.
         */
        internal fun of(
            holdings: Holdings,
            implemented: ULong,
        ): AccountState {
            val held = holdings.statements
            val resolved = if (held.values.any { it is CarriesCutOffs && it.pages != null }) {
                held.mapValues { (_, s) -> if (s is CarriesCutOffs) s.resolved(held) else s }
            } else {
                held
            }
            val lists = RemovalLists(resolved.values, holdings.host)
            val counting = resolved.filterValues { !lists.voids(it) }
            return Builder(holdings, counting, implemented).build()
        }
    }

    private class Builder(
        private val holdings: Holdings,
        private val counting: Map<Id, Statement>,
        private val implemented: ULong,
    ) {
        private val host = holdings.host
        private val hostHeld = host in holdings.statements

        // A removal can arrive before the corresponding personAdd.
        private val removedPeople = countingOf<PersonRemove>().mapTo(HashSet()) { it.person }
        private val people = people()
        private val created = countingOf<Create>().map { it.id }.toSet()
        private val deleted = countingOf<CollectionDelete>()
            .filter { namesCollection(it.collection) }
            .map { it.collection }
            .toSet()
        private val revoked = countingOf<Revoke>().map { it.grant }.toSet()

        private val minimumVersion = minimumVersionOf(counting.values)

        fun build() = AccountState(
            counting = counting,
            people = people,
            removedPeople = removedPeople,
            devices = devices(),
            access = access(),
            created = created,
            deleted = deleted,
            collections = created - deleted,
            revoked = revoked,
            purged = countingOf<Purge>()
                .filter { namesCollection(it.collection) }
                .flatMap { purge -> purge.items.map { ItemKey(purge.collection, it) } }
                .toSet(),
            minimumVersion = minimumVersion,
            belowMinimum = if (implemented == IMPLEMENTED_VERSION) {
                AccountFormats.Current.writer(minimumVersion) == null
            } else {
                minimumVersion > implemented
            },
        )

        private inline fun <reified T : Statement> countingOf(): List<T> = counting.values.filterIsInstance<T>()

        /** A person is active if `genesis` or a `personAdd` made them and no `personRemove` names them. */
        private fun people(): Map<Id, Boolean> {
            val host = if (hostHeld) mapOf(host to true) else emptyMap()
            return host + countingOf<PersonAdd>().associate { it.id to (it.id !in removedPeople) }
        }

        /**
         * A device is active if no `deviceCut` names it, nor a `deviceRemove` of the person whose
         * `deviceAdd` made it, and its person is active.
         */
        private fun devices(): Map<Id, DeviceStanding> {
            val cut = countingOf<DeviceCut>().map { it.device }
            val removed = countingOf<DeviceRemove>()
                .filter(holdings::isOwnRemoval)
                .map { it.device }
            val dead = (cut + removed).toSet()
            return countingOf<DeviceAdd>().associate { add ->
                val active = add.id !in dead && people[add.by] == true
                add.id to DeviceStanding(add.by, active)
            }
        }

        /** The host has everything; a guest has the highest of their live grants on a collection that exists. */
        private fun access(): Map<PersonInCollection, AccessLevel> {
            val exists = created - deleted
            val hosts = exists.associate { PersonInCollection(host, it) to AccessLevel.Host }
            val guests = countingOf<Grant>()
                .filter { grant ->
                    grant.id !in revoked && people[grant.person] == true &&
                        grant.collection in exists && grant.person != host
                }
                .groupBy({ PersonInCollection(it.person, it.collection) }, { it.level.toAccess() })
                .mapValues { (_, levels) -> levels.max() }
            return (if (hostHeld) hosts else emptyMap()) + guests
        }

        /**
         * Only a `create` makes a collection: a `purge` or a `collectionDelete` that names another
         * statement the device holds names none. An id it does not hold is taken as named.
         */
        private fun namesCollection(collection: Id): Boolean =
            holdings.statement(collection)?.let { it is Create } ?: true
    }
}

/** A person can remove only a device of their own. */
internal fun Holdings.isOwnRemoval(removal: DeviceRemove): Boolean = statement(removal.device)?.by == removal.by

/** What a person may do whose only live grant is of [this] level. */
fun GrantLevel.toAccess(): AccessLevel = when (this) {
    GrantLevel.View -> AccessLevel.View
    GrantLevel.Edit -> AccessLevel.Edit
}
