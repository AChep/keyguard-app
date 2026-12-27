package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.IMPLEMENTED_VERSION
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement

/**
 * What a device holds of one account, by question. The app answers them from its tables
 * inside the one transaction a pass runs in, each by an index; no question hands back all
 * headers. A header comes with the facts the app keeps for it.
 */
interface Questions {
    /** Everything of the statement kind, as a whole value: tens to hundreds of objects. */
    fun statements(): StatementsHeld

    /** The header [id], if the device holds it. By the entry's id. */
    fun header(id: Id): HeldHeader?

    /** The headers that name [id] as `prev`. By `prev`. */
    fun following(id: Id): List<HeldHeader>

    /** The headers that name [id] in `replaces`. By each id of `replaces`. */
    fun naming(id: Id): List<HeldHeader>

    /** The headers of [chain]. By `dev` and `auth`. */
    fun chain(chain: ChainId): List<HeldHeader>

    /** The headers of [item], whether the device reads them or not. By [StatementsHeld.itemOf]. */
    fun item(item: ItemKey): List<HeldHeader>

    /** Whether the device holds the payload of [entry], or erased it. By the entry's id. */
    fun payload(entry: Id): PayloadState
}

/**
 * Everything a device holds of the statement kind.
 *
 * @property statements the statements it took and keeps, by id.
 * @property keptBeside the void `deviceAdd` statements it keeps beside a header of their
 * device.
 * @property foundVoid the statements it was offered and found void, which it does not keep.
 * @see Holdings for the other properties.
 */
data class StatementsHeld(
    val account: Account,
    val person: Id,
    val device: Id?,
    val statements: Map<Id, Statement>,
    val keptBeside: Map<Id, Statement>,
    val foundVoid: Set<Id>,
) {
    /**
     * These statements as holdings with no header and no payload, for the rules that read
     * statements alone: the state, the keys, the rules of one header, and erasing.
     */
    internal val asHoldings = Holdings(
        account = account,
        person = person,
        device = device,
        statements = statements,
        keptBeside = keptBeside,
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = foundVoid,
    )

    /** The account's state by these statements, made once: a body property, out of `equals`. */
    internal val state: AccountState by lazy(LazyThreadSafetyMode.PUBLICATION) { AccountState.of(asHoldings) }

    /** Only owner decisions in a shared account can authorize current or superseded images. */
    val vaultIconChanges: List<Settings> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (account.type == AccountType.Shareable) {
            statements.values.filterIsInstance<Settings>()
                .filter { it.by == account.host && it.personSigned && it.icon != null }
        } else {
            emptyList()
        }
    }

    /** Each mailbox page, session and profile projection uses the same winning decision. */
    val vaultIcon: Settings? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        vaultIconChanges.maxWithOrNull(compareBy<Settings> { it.base.n }.thenBy { it.id })
    }

    /** A simulated build may judge the same snapshot at a different version. */
    internal fun stateFor(implemented: ULong): AccountState =
        if (implemented == IMPLEMENTED_VERSION) state else AccountState.of(asHoldings, implemented)

    /** The account's keys by these statements, made once, as [state] is. */
    internal val keys: KeyState by lazy(LazyThreadSafetyMode.PUBLICATION) { KeyState.of(asHoldings, state) }

    /** A statement the device holds, keeps beside a header or has already found void. */
    internal fun knowsStatement(id: Id): Boolean = asHoldings.holdsStatement(id) || id in foundVoid

    /**
     * The item [header] changes. Its collection follows from these statements, so the app
     * writes the column the item's index is on again in a rebuild.
     */
    fun itemOf(header: EntryHeader): ItemKey = ItemKey(asHoldings.collectionOf(header), header.change.item)

    companion object {
        /** What [holdings] holds of the statement kind. */
        fun of(holdings: Holdings) = StatementsHeld(
            account = holdings.account,
            person = holdings.person,
            device = holdings.device,
            statements = holdings.statements,
            keptBeside = holdings.keptBeside,
            foundVoid = holdings.foundVoid,
        )
    }
}

/**
 * A header the device holds, with the facts the app keeps for it.
 *
 * @property facts as the last pass or rebuild left them; null for a header of the change the
 * pass is now told of, which none has judged yet.
 */
data class HeldHeader(
    val header: EntryHeader,
    val facts: HeaderFacts?,
)

/**
 * What the app keeps for a header between passes (`nativeEntry`), each a
 * function of what the device holds.
 *
 * @property readable the device holds its key; no rule reads a header it does not.
 * @property whole rule 3; false for a header the device does not read.
 * @property verdict counts, void, or cannot tell; null exactly for a header the device does
 * not read.
 */
data class HeaderFacts(
    val readable: Boolean,
    val whole: Boolean,
    val verdict: EntryVerdict?,
) {
    init {
        require(readable == (verdict != null)) { "A header has a verdict exactly when the device reads it." }
        require(readable || !whole) { "A header the device does not read is not whole." }
    }

    companion object {
        /** The facts of a header the device does not read. */
        val Unread = HeaderFacts(readable = false, whole = false, verdict = null)
    }
}

/** What a device holds of an entry's payload (`nativePayload`). */
enum class PayloadState {
    Held,

    /** Erased: the header stays. */
    Erased,

    /** Never held: the entry deletes fields only, or the payload has not come. */
    Absent,
}
