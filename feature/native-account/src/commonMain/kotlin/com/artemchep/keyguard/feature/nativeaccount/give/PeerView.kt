package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * One peer as the giving device's state sees it. Everything here reads the statements the
 * giver holds and nothing else. It is made at no cost: the state is the giver's, shared by
 * every peer's view of one snapshot ([GiverState]).
 *
 * @property giverState the giver's state: what it holds of the statement kind, and what that gives.
 * @property peer the peer's device: the id of its `deviceAdd`.
 * @param recordedPerson the peer's person as the app recorded it when it last held the peer's
 * `deviceAdd`: a removal drops a removed person's `deviceAdd`, and the giver still hands the
 * peer the removal that names its person.
 */
@Suppress("TooManyFunctions") // One question for each kind of thing a giver hands or asks for.
class PeerView(
    val giverState: GiverState,
    val peer: Id,
    recordedPerson: Id? = null,
) {
    /** What the giver holds of the statement kind. */
    val statements: StatementsHeld get() = giverState.statements

    private val holdings: Holdings get() = giverState.holdings

    /** The account's state by the giver's statements. */
    val state: AccountState get() = giverState.state

    /**
     * The peer's person, from its `deviceAdd`, counting or kept beside a header, or as the app
     * recorded it; null where it has neither. A statement of another kind held under the peer's
     * id is no `deviceAdd`, and its signer is not the peer's person.
     */
    val person: Id? = (holdings.statement(peer) as? DeviceAdd)?.by ?: recordedPerson

    /**
     * There is a session with the peer: it is an active device by the giver's state (With a
     * device that is not active, a device keeps no session). Checked before the handshake and
     * again whenever a statement is taken.
     */
    val isActive: Boolean = state.isActive(peer) && peer != statements.device

    /**
     * The giver serves: its build is not below the account's minimum version. One that is
     * hands nothing to anyone, answers no ask and helps no pairing; it still shows its ends,
     * asks for what it lacks and takes what it can read.
     */
    val serves: Boolean = !state.belowMinimum

    /**
     * The giver may hand [statement] to the peer: any statement to an active device; to one that
     * is not, only what [mayHandNotActive] lets go to it, by the peer's [person].
     */
    fun mayHand(statement: Statement): Boolean = isActive || mayHandNotActive(statement, peer, person)

    /** The order statements go to the peer in. */
    internal val order: Comparator<Statement> get() = giverState.orderToward(person)

    /** The grants of the peer's person that go before one of [removals] ([GiverState.grantsBefore]). */
    internal fun grantsBefore(removals: Set<Id>): List<Id> = giverState.grantsBefore(removals, person)

    /**
     * What answers the peer's ask for the statement [id], in the order it goes: the grants that
     * go before it ([grantsBefore]), and the statement. Empty where the giver does not hold it
     * or may not hand it.
     */
    fun answerOf(id: Id): List<Id> {
        val asked = statements.statements[id]?.takeIf(::mayHand) ?: return emptyList()
        return grantsBefore(setOf(asked.id)) + asked.id
    }

    /**
     * The giver may hand the name record of [person] to the peer:
     * only to an active device; the host's to everyone; a person's to the host's devices, to
     * that person's own, and to the devices of people who share a collection with that person.
     * Only of a person who is in the account now.
     */
    fun mayHandName(person: Id): Boolean {
        val peerPerson = this.person ?: return false
        val host = holdings.host
        return isActive && state.people[person] == true &&
            (person == host || peerPerson == host || peerPerson == person || sharesCollection(person, peerPerson))
    }

    /** Only shared accounts have an owner icon. Its audience is the same as the owner's name. */
    internal fun mayHandVaultIcon(): Boolean =
        statements.account.type == AccountType.Shareable && mayHandName(holdings.host)

    /**
     * The giver may hand the recovery box of [person] to the peer (every device of an account
     * holds everyone's box): to any active device, of a person who is in the account now.
     */
    fun mayHandBox(person: Id): Boolean = isActive && state.people[person] == true

    private fun sharesCollection(
        one: Id,
        other: Id,
    ): Boolean = state.collections.any { state.accessOf(one, it) != null && state.accessOf(other, it) != null }

    /**
     * The giver may hand [header], its payload or a blob it lists, to the peer: a private
     * part's only to an active device of that part's person; a collection's only to an active
     * device whose person may read the collection. A header whose collection the giver cannot
     * tell, lacking its `auth`, goes to nobody.
     */
    fun mayHand(header: EntryHeader): Boolean {
        val part = privatePartOf(header)
        return if (part != null) {
            state.isActiveDeviceOf(peer, part) && peer != statements.device
        } else {
            mayHandCollection(holdings.collectionOf(header))
        }
    }

    /** The giver may hand the entries of [chain] to the peer, see [mayHand]. */
    fun mayHand(chain: ChainId): Boolean {
        val collection = holdings.collectionOfAuth(chain.auth)
        val part = holdings.privatePartOf(collection)
        return if (part != null) {
            state.isActiveDeviceOf(peer, part) && peer != statements.device
        } else {
            mayHandCollection(collection)
        }
    }

    private fun mayHandCollection(collection: Id?): Boolean =
        isActive && person != null && state.accessOf(person, collection) != null

    /**
     * The person whose private part [header] is of, null for a collection's: by its `auth`
     * where the giver holds it, else by its key (a header of a private part is told by its
     * `gen`).
     */
    fun privatePartOf(header: EntryHeader): Id? = holdings.privatePartOfHeader(header)

    /**
     * The giver asks the peer for a header that an entry of [item] names and it lacks: where the
     * entry is of a collection it reads, of no item a `purge` names, and the peer's person is
     * the host or someone a held `grant` of that collection names. Nobody is asked for what an
     * entry of a private part names.
     */
    fun mayAskFor(item: ItemKey): Boolean = item !in state.purged && mayAskAbout(item.collection)

    /**
     * The giver asks the peer for a `prev` it lacks behind an entry a cut-off over [chain]
     * names (as it asks for a named header): where the
     * chain is of a collection it reads, not of a private part, and the peer's person is the
     * host or someone a held `grant` of that collection names.
     */
    fun mayAskForPrev(chain: ChainId): Boolean = mayAskAbout(holdings.collectionOfAuth(chain.auth))

    private fun mayAskAbout(collection: Id?): Boolean =
        holdings.privatePartOf(collection) == null && state.accessOf(holdings.person, collection) != null &&
            person != null && person in askWhom(collection)

    /**
     * Whom a device asks for a named header of an entry of [collection]: the host, and every
     * person a held `grant` of that collection names, whether or not they still read it.
     */
    fun askWhom(collection: Id?): Set<Id> = setOf(holdings.host) + holdings.statements.values
        .filterIsInstance<Grant>()
        .filter { it.collection == collection && it.by == holdings.host }
        .map { it.person }

    /**
     * The removals that shut someone out that the giver holds, of the host and of each of
     * [writers]: by signer, each sorted; a signer with none is left out.
     */
    fun removalsOf(writers: Set<Id>): Map<Id, List<Id>> = giverState.removalsOf(writers)

    /**
     * The `deviceAdd` of [device] that the giver holds, counting or kept beside a header; null
     * where it holds none. Only a `deviceAdd` answers: a statement of another kind held under
     * that id is not one, and gives neither the bytes that go beside a header nor its writer.
     */
    fun deviceAddOf(device: Id): DeviceAdd? = holdings.statement(device) as? DeviceAdd

    /** The person whose device wrote [header], as the giver can tell it from a `deviceAdd` it holds. */
    fun writerOf(header: EntryHeader): Id? = deviceAddOf(header.device)?.by

    /** The giver holds the `deviceAdd` of [device], see [deviceAddOf]: it goes beside that device's headers. */
    fun holdsDeviceAdd(device: Id): Boolean = deviceAddOf(device) != null
}

/**
 * The giver may hand [statement] to [peer], a device that is not active: only the `deviceCut`
 * that names it, the `deviceRemove` that names it signed by [peerPerson], or the `personRemove`
 * that names [peerPerson]. [peerPerson] is its person where the giver can tell it; where it
 * cannot, any `deviceRemove` that names the device goes. Any person may sign a `deviceRemove`,
 * and only its person's stops the device: another's would take the room of the one that does.
 * The one rule for such a device: [PeerView.mayHand] asks it of one peer, and
 * [GiverState.notActiveReceiversOf] answers it for every such device at once.
 */
fun mayHandNotActive(
    statement: Statement,
    peer: Id,
    peerPerson: Id?,
): Boolean = when (statement) {
    is DeviceRemove -> statement.device == peer && (peerPerson == null || statement.by == peerPerson)
    is DeviceCut -> statement.device == peer
    is PersonRemove -> peerPerson != null && statement.person == peerPerson
    else -> false
}

/**
 * Whether [this] is a removal, a statement that shuts someone out: `true` for the host's
 * (`personRemove`, `deviceCut`, `revoke`), `false` for a guest's own `deviceRemove`, null for any
 * other statement.
 */
internal fun Statement.removal(): Boolean? = when (this) {
    is PersonRemove, is DeviceCut, is Revoke -> true

    is DeviceRemove -> false

    is Genesis, is Settings, is PersonAdd, is Rename, is Create, is Grant, is Rekey, is Purge,
    is CollectionDelete, is DeviceAdd, is CutPage,
    -> null
}

/** `personRemove`, `deviceRemove`, `deviceCut` and `revoke`: the removals that shut someone out. */
fun Statement.isRemovalThatShuts(): Boolean = removal() != null

/**
 * The person whose private part [header] is of, by the statements of [this]: by its `auth`
 * where held, else by its key; null for a collection's.
 */
fun Holdings.privatePartOfHeader(header: EntryHeader): Id? = if (holdsStatement(header.auth)) {
    privatePartOf(collectionOf(header))
} else {
    (header.key as? KeyRef.OfPrivatePart)?.person
}
