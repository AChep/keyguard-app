package com.artemchep.keyguard.provider.nativeaccount.people

import app.cash.sqldelight.TransactionCallbacks
import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.p2psync.model.DeviceRecordRules
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * A device of a person, by the id of its `deviceAdd`, and whether it is active; with the [label]
 * and [platform] its `deviceAdd` carries, each null where it carries none, or one that is not
 * fit to show ([DeviceRecordRules]).
 */
data class NativePersonDevice(
    val id: Id,
    val active: Boolean,
    val label: String? = null,
    val platform: String? = null,
    val removal: NativeDeviceRemoval? = null,
) {
    val canCut: Boolean
        get() = active || removal == NativeDeviceRemoval.Removed || removal == NativeDeviceRemoval.Lost
}

/** Only a person's own report stops sync without cutting off edits. */
enum class NativeDeviceRemoval {
    Removed,
    Lost,
    PendingCut,
    Cut,
}

/** Match reports to the registered person. A host decision takes precedence in either arrival order. */
private fun AccountState.deviceRemovals(): Map<Id, NativeDeviceRemoval> = buildMap {
    countingOf<DeviceRemove>().forEach { report ->
        if (devices[report.device]?.person == report.by) {
            if (report.lost) {
                put(report.device, NativeDeviceRemoval.Lost)
            } else if (report.device !in this) {
                put(report.device, NativeDeviceRemoval.Removed)
            }
        }
    }
    countingOf<DeviceCut>().forEach { cut ->
        put(cut.device, NativeDeviceRemoval.Cut)
    }
    pendingCuts.filterIsInstance<DeviceCut>().forEach { cut ->
        put(cut.device, NativeDeviceRemoval.PendingCut)
    }
}

/**
 * A grant a person was given, by the id of its `grant`: on [collection], to view or to edit, and
 * whether it is [live], made and not revoked.
 */
data class NativePersonGrant(
    val id: Id,
    val collection: Id,
    val level: GrantLevel,
    val live: Boolean,
)

/**
 * A person of a native account as this device knows them: their id,
 * the id of the `genesis` or `personAdd` that made them; their [name] where the device holds
 * their name record, null otherwise; whether they are the host, this device's own person, and
 * active; their devices; and the grants they were given, live or revoked.
 */
data class NativePerson(
    val id: Id,
    val name: String?,
    val isHost: Boolean,
    val isOwn: Boolean,
    val active: Boolean,
    val devices: List<NativePersonDevice>,
    val grants: List<NativePersonGrant>,
    val nameId: Id? = null,
)

/**
 * This device of a native account, for a screen: the id of its own `deviceAdd`, and whether it
 * has [stopped]: it holds its own `deviceRemove` or `deviceCut`, or its
 * person was removed, as the saver asks before it writes; and whether this build is
 * [belowMinimum], below the account's minimum version: it shows what the
 * device holds and changes nothing until the app is updated.
 */
data class NativeThisDevice(
    val id: Id,
    val stopped: Boolean,
    val belowMinimum: Boolean = false,
    val pendingCuts: Boolean = false,
) {
    /** Only such a device exchanges item data with others, and may show their state. */
    internal val exchangesItems: Boolean get() = !stopped && !belowMinimum && !pendingCuts
}

/**
 * The people of a native account and this device of it, read together from one store, for a
 * screen that shows both ([NativeAccountPeople.peopleNow]).
 */
data class NativePeopleNow(
    val people: List<NativePerson>,
    val thisDevice: NativeThisDevice?,
)

/**
 * A collection this device keeps a copy of, with its [name] as the copy's
 * own `collection` row shows it; null where it has no such row.
 */
data class NativeKeptCollection(
    val collection: Id,
    val name: String?,
)

/**
 * The people of a native account, for a screen: read off the statements the device holds that
 * count, with the names of the name records it holds, and nothing it does not hold. A guest's
 * device holds only the names it is allowed to receive; the others show with no name. A
 * device's label is in its `deviceAdd`, which every device of the account holds.
 */
class NativeAccountPeople(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    /** The vault's statement snapshots, which [peopleNow] takes the statements from. */
    private val snapshots: NativeStatementSnapshots? = null,
) {
    private val primitives = Primitives(crypto)

    private companion object {
        const val TAG = "NativeAccountPeople"
    }

    /**
     * The people of the account [accountId], by its local id, and this device of it, read together
     * from one store as the device's statements and name records change ([NativePeopleNow]). Each
     * change of a statement table or of a name table, of any account, is first told by what the
     * people are read from ([PeopleVersion]): they are read again only where that changed.
     */
    fun peopleNow(accountId: String): Flow<NativePeopleNow> = observe(accountId) { database, transaction ->
        val store = storeOf(database, accountId, transaction) ?: return@observe NativePeopleNow(emptyList(), null)
        NativePeopleNow(people = peopleOf(store), thisDevice = store.thisDevice())
    }

    internal fun deviceRecord(
        accountId: String,
        device: Id,
    ): Flow<NativeDeviceRecord?> = observe(accountId, watchRegistration = true) { database, transaction ->
        if (database.profileQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_?.hidden != false) {
            return@observe null
        }
        val store = storeOf(database, accountId, transaction) ?: return@observe null
        val local = store.thisDevice() ?: return@observe null
        store.deviceRecord(database, peopleOf(store), local, device)
    }

    /** Only read the receipt history while the log is open. */
    internal fun activity(accountId: String): Flow<NativeActivity> = observe(accountId) { database, transaction ->
        val store = storeOf(database, accountId, transaction) ?: return@observe NativeActivity(emptyList(), emptyList())
        NativeActivity(peopleOf(store), store.activity(database))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> observe(
        accountId: String,
        watchRegistration: Boolean = false,
        read: (Database, TransactionCallbacks) -> T,
    ): Flow<T> = flow { emit(db.get().bind()) }
        .flatMapLatest { database ->
            val statements = database.nativeStatementQueries.countByAccountId(accountId).asFlow()
            val names = database.nativeNameQueries.countByAccountId(accountId).asFlow()
            // Under the vault's lock, as every other read of the account: a transaction of its
            // own beside a writer's is two on one connection, where a platform has but one.
            val versions = combine(statements, names) { _, _ -> Unit }
                .map { db.mutate(TAG) { it.transactionWithResult { it.peopleVersion(accountId) } }.bind() }
                .distinctUntilChanged()
            val changes = if (watchRegistration) {
                val accounts = database.accountQueries.getByAccountId(accountId).asFlow()
                val profiles = database.profileQueries.getByAccountId(accountId).asFlow()
                combine(versions, accounts, profiles) { version, _, _ -> version }
            } else {
                versions
            }
            changes.map { db.mutate(TAG) { it.transactionWithResult { read(it, this) } }.bind() }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    /**
     * The people of the account [accountId], by its local id, as the device's statements and
     * name records change: the host first, then by id. Empty where the account is not there or
     * has an unsupported format. A screen that shows [thisDevice] too reads [peopleNow].
     */
    fun people(accountId: String): Flow<List<NativePerson>> = peopleNow(accountId)
        .map { it.people }
        .distinctUntilChanged()

    /**
     * This device of the account [accountId], as the device's statements change; null where the
     * account is not there, has an unsupported format, or names no device of its own yet.
     */
    fun thisDevice(accountId: String): Flow<NativeThisDevice?> = peopleNow(accountId)
        .map { it.thisDevice }
        .distinctUntilChanged()

    /** This device of the account [accountId], inside the caller's transaction; see [thisDevice]. */
    fun readThisDevice(
        database: Database,
        accountId: String,
    ): NativeThisDevice? = storeOf(database, accountId)?.thisDevice()

    /**
     * The collections this device keeps a copy of in the account [accountId], by id, as its
     * copies change; empty where the account is not there or its format is unsupported.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun keptCopies(accountId: String): Flow<List<NativeKeptCollection>> = flow { emit(db.get().bind()) }
        .flatMapLatest { database ->
            database.nativeCopyQueries.getCopies(accountId).asFlow()
                // Under the vault's lock, as every other read of the account.
                .map { db.mutate(TAG) { it.transactionWithResult { readKeptCopies(it, accountId) } }.bind() }
        }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    /** The collections this device keeps a copy of, inside the caller's transaction; see [keptCopies]. */
    fun readKeptCopies(
        database: Database,
        accountId: String,
    ): List<NativeKeptCollection> {
        val store = storeOf(database, accountId) ?: return emptyList()
        return NativeKeptCopies(database, store).collections().map { collection ->
            // The copy's own `collection` row: the one of its rows that names no item.
            val name = database.nativeCopyQueries.getRowsOf(accountId, collection.toByteArray())
                .executeAsList()
                .firstOrNull { it.item == null }
                ?.let { database.collectionQueries.getByCollectionId(it.rowId).executeAsOneOrNull() }
                ?.data_
                ?.name
            NativeKeptCollection(collection, name)
        }
    }

    /**
     * The store of the account [accountId], null where it is not there: one that takes the
     * statements from the vault's snapshots where it is given the caller's [transaction].
     */
    private fun storeOf(
        database: Database,
        accountId: String,
        transaction: TransactionCallbacks? = null,
    ): NativeAccountStore? = database.nativeAccountToken(accountId)
        ?.let { token ->
            NativeAccountStore(database, token, primitives, shared = transaction?.let { snapshots?.within(it) })
        }

    /** The people of the account of [store], inside the caller's transaction; see [people]. */
    private fun peopleOf(store: NativeAccountStore): List<NativePerson> {
        // The state of the statements' snapshot: made once for each of them, and shared.
        val state = store.giverState().state
        val host = store.account.host
        val grants = state.countingOf<Grant>().groupBy { it.person }
        val devices = state.devices.entries.groupBy { it.value.person }
        val removals = state.deviceRemovals()
        return state.people
            .map { (person, active) ->
                val nameId = store.currentNameId(person)
                NativePerson(
                    id = person,
                    name = nameId?.let(store::name),
                    nameId = nameId,
                    isHost = person == host,
                    isOwn = person == store.person,
                    active = active,
                    devices = devices[person].orEmpty()
                        .map { (device, standing) ->
                            personDevice(device, standing.active, state.counting[device], removals[device])
                        }
                        .sortedBy { it.id },
                    grants = grants[person].orEmpty()
                        .map { NativePersonGrant(it.id, it.collection, it.level, live = it.id !in state.revoked) }
                        .sortedBy { it.id },
                )
            }
            .sortedWith(compareBy<NativePerson> { !it.isHost }.thenBy { it.id })
    }
}

/** The device [id], with what its `deviceAdd`, [add], calls it, where that is fit to show. */
private fun personDevice(
    id: Id,
    active: Boolean,
    add: Statement?,
    removal: NativeDeviceRemoval?,
): NativePersonDevice {
    val deviceAdd = add as? DeviceAdd
    return NativePersonDevice(
        id = id,
        active = active,
        removal = removal,
        label = deviceAdd?.label?.takeIf(DeviceRecordRules::isValidLabel),
        platform = deviceAdd?.platform?.takeIf { it.isNotEmpty() && DeviceRecordRules.isValidPlatform(it) },
    )
}

/**
 * What the people of an account and this device are read from changes with: the account's
 * state number, raised by every change to its statements, and its name records, which are
 * only ever added. Null [stateNumber] where the account is not there.
 */
private data class PeopleVersion(
    val stateNumber: Long?,
    val names: Long,
)

/** What the people of the account [accountId] are read from now ([PeopleVersion]). */
private fun Database.peopleVersion(accountId: String) = PeopleVersion(
    stateNumber = nativeAccountStateQueries.getByAccountId(accountId).executeAsOneOrNull()?.stateNumber,
    names = nativeNameQueries.countByAccountId(accountId).executeAsOne(),
)

/** This device of the account of [this] store, for a screen ([NativeThisDevice]); null where it names none. */
private fun NativeAccountStore.thisDevice(): NativeThisDevice? {
    val device = device ?: return null
    return NativeThisDevice(
        device,
        stopped = isStopped(),
        belowMinimum = isBelowMinimum(),
        pendingCuts = giverState().state.pendingCuts.isNotEmpty(),
    )
}
