@file:Suppress("TooManyFunctions") // For whom, what is owed, and the items: the mailbox's questions, one each.

package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.account.raisedMinimum
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.MAILBOX_SIGNED_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.PERSON_SIGNATURE_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

// What a giver leaves a device that is not online, and for whom; what a receiver takes of an
// item. The app decides when; nothing here keeps anything between calls.

/** The active devices of one person that a giver leaves items for. */
const val MAILBOX_DEVICES_PER_PERSON: Int = 2

/**
 * A person's device after the first is left items only if met this recently: 3 days. The relay
 * keeps an item 2 to 7 days, so a device not met for longer would likely let it expire unread,
 * and would take the place of one that fetches it.
 */
const val MAILBOX_LATER_DEVICE_MET_MILLIS: Long = 3L * 24 * 60 * 60 * 1000

/**
 * What an item holds beside its bundle's elements, counted high: the signed object's list, the
 * body's head, `v`, `acct`, `from` and `to`, the signature, and the head of each of the bundle's
 * nine fields.
 */
private const val ITEM_FIXED = 192L + PERSON_SIGNATURE_SIZE

/** A signer's row of removals beside its ids, counted high: the row's head, the signer and the ids' head. */
private const val REMOVAL_ROW = 48L

/**
 * How a mailbox item is fitted: one message, with its removals and nothing cut short, and each
 * `deviceAdd` once.
 */
private fun MailboxBudget.packing() = (signedLimit - ITEM_FIXED).coerceAtLeast(0L).let { room ->
    // A conservative count may put a complete row just over the limit. Bound the work of
    // building it (object and removal estimates are less than twice their encoded size),
    // then check its actual signed size before admitting it. Never cut its named headers.
    val alone = signedLimit.coerceAtLeast(0) * 2L
    BundleBudget(
        bundle = room,
        entry = alone,
        removalRow = REMOVAL_ROW,
        dropsWhatDoesNotFit = true,
        deviceAddCopies = 1,
        alone = alone,
    )
}

// ---------------------------------------------------------------------------- for whom

/**
 * The devices a giver leaves items for.
 *
 * @property active of each person with an active device, at most [MAILBOX_DEVICES_PER_PERSON]
 * of those devices, the ones met most recently: the first always, the others only where met
 * within [MAILBOX_LATER_DEVICE_MET_MILLIS]; never the giver. By person, then as chosen.
 * @property notActive every device that is not active and whose `deviceAdd` the giver holds,
 * counting or kept beside a header: such a device may be left only its removals
 * ([mayHandNotActive]; [GiverState.notActiveReceiversOf]). By id.
 */
data class MailboxReceivers(
    val active: List<Id>,
    val notActive: List<Id>,
) {
    /** Both, the active devices first. */
    val all: List<Id> get() = active + notActive

    /** [notActive] as a set, made the first time it is asked for. */
    private val notActiveSet: Set<Id> by lazy(LazyThreadSafetyMode.PUBLICATION) { notActive.toHashSet() }

    /** [device] is one of [active] or [notActive]: [all] without making it. */
    operator fun contains(device: Id): Boolean = device in active || device in notActiveSet
}

/**
 * Whom the device of [giverState] leaves mailbox items for: the active devices
 * [mailboxActiveReceivers] picks by [lastMet] and [now], and every device that is not active
 * whose `deviceAdd` it holds ([GiverState.notActive]).
 */
fun mailboxReceivers(
    giverState: GiverState,
    lastMet: (Id) -> Long?,
    now: Long,
): MailboxReceivers = MailboxReceivers(mailboxActiveReceivers(giverState, lastMet, now), giverState.notActive)

/**
 * The active devices the device of [giverState] leaves mailbox items for ([MailboxReceivers.active]):
 * of each person's active devices the two it met most recently, by [lastMet] (when the app last
 * met each device, null where never, as [rooms] takes it; a tie goes to the lower id), the second
 * only where met within [MAILBOX_LATER_DEVICE_MET_MILLIS] by [now]. A person's own other devices
 * are among the persons' too. So a person with one device in regular use is not left a second
 * copy for a device seldom online. It reads the account's state, and [lastMet] only of a person
 * with more than one active device; nothing of the devices that are not active.
 */
fun mailboxActiveReceivers(
    giverState: GiverState,
    lastMet: (Id) -> Long?,
    now: Long,
): List<Id> {
    val me = giverState.statements.device
    return giverState.activeByPerson.entries
        .sortedBy { it.key }
        .map { (_, devices) -> devices.filter { it != me } }
        .filter { it.isNotEmpty() }
        .flatMap { devices -> chosenOf(devices, lastMet, now) }
}

/**
 * [device] is one of [mailboxActiveReceivers] by [lastMet] and [now]: the same rule, asked of
 * one device. It looks only at the active devices of its person ([GiverState.activeOf]), and
 * reads [lastMet] only of them: no other device, active or not, costs anything. A device that is
 * not active, or the giver itself, is not.
 */
fun isMailboxActiveReceiver(
    giverState: GiverState,
    device: Id,
    lastMet: (Id) -> Long?,
    now: Long,
): Boolean {
    val me = giverState.statements.device
    val standing = giverState.state.devices[device]
    if (standing == null || !standing.active || device == me) return false
    val devices = giverState.activeOf(standing.person).filter { it != me }
    return device in chosenOf(devices, lastMet, now)
}

/**
 * Of one person's active [devices], the ones a giver leaves items for: the two met most recently
 * by [lastMet], a tie to the lower id, the second only where met within
 * [MAILBOX_LATER_DEVICE_MET_MILLIS] by [now].
 */
private fun chosenOf(
    devices: Collection<Id>,
    lastMet: (Id) -> Long?,
    now: Long,
): List<Id> {
    val recent = compareByDescending<Id> { lastMet(it) ?: Long.MIN_VALUE }.thenBy { it }
    val metLately = { device: Id -> lastMet(device)?.let { now - it <= MAILBOX_LATER_DEVICE_MET_MILLIS } == true }
    val ranked = devices.sortedWith(recent).take(MAILBOX_DEVICES_PER_PERSON)
    return ranked.take(1) + ranked.drop(1).filter(metLately)
}

// ---------------------------------------------------------------------------- what is owed

/**
 * What a device holds that a receiver lacks by the ends it showed, and may be left.
 *
 * @property statements in a session's order.
 * @property entries in the order a session hands them.
 * @property behind the chains whose walk back from this device's end does not reach what the
 * receiver showed within the caller's limit: they are owed nothing by mailbox, and go by session.
 * @property more the walks stopped at the caller's limit of entries: ask again once these are left.
 * @property moreStatements more statements are owed than the caller's limit of them: ask again
 * once these are left.
 * @property place where the repair stands after [statements], a page of them; null where no
 * place was given ([owedByEnds]).
 */
data class Owed(
    val statements: List<Id>,
    val entries: List<Id>,
    val behind: List<ChainId> = emptyList(),
    val more: Boolean = false,
    val moreStatements: Boolean = false,
    val place: RepairPlace? = null,
)

/**
 * Where the mailbox's repair of one active receiver stands: what a person's row that differs
 * owes it goes a page at a time. A page holds this device's tips the receiver does not show
 * first, then the removals the owed entries need, then the rest of what is owed, in a session's
 * order from after [after], round to the start.
 *
 * A cycle holds each place of that rest once. The places are those of a session's order with no
 * grant before a removal ([sessionOrder]): it orders every statement by the statement alone, so no
 * place moves within a cycle. A grant that goes before a removal keeps its own place, and the
 * items bring it forward ([leaveItems]). A cycle holds the rest from after [from] round to
 * [from], and its pages have held those from after [from] to [after]. A place is held once,
 * whether the rest gained or lost statements meanwhile, and one that cannot go (larger than an
 * item) counts as held. Once every place was held, [done], no page holds more of it until a new
 * cycle. The app keeps it, and starts a new cycle where it did: [from] and [after] both at the
 * last place held, so that it holds the whole round from there.
 *
 * @property after the last of the rest a page held; null before the first.
 * @property from where this cycle started: the [after] of then; null at the start of the order.
 * With [after] at the same place, and not [done], the cycle held nothing yet.
 * @property done this cycle held every place of the rest.
 */
data class RepairPlace(
    val after: Id? = null,
    val from: Id? = null,
    val done: Boolean = false,
)

/**
 * What [receiver] is owed by the ends it [shown] in an item, or a session (a giver leaves a
 * statement again when a device shows that it lacks it): of each person whose statements the
 * ends show otherwise than this device's, in their tips, count or digest, the statements they do
 * not show, at most [statementLimit] of them; the entries of each chain whose walk back from
 * this device's ends reaches what the receiver showed within [limit] entries, as a session walks
 * them, at most [limit] in all. A chain further behind is owed nothing ([Owed.behind]). The
 * removals the items of the owed entries name ([itemEntry]) are among those statements where
 * their signer's rows differ; with equal rows the receiver holds them. Only what
 * [PeerView.mayHand] allows: to a device that is not active, only its removals and no entry.
 * Nothing from a giver below the minimum ([PeerView.serves]). [receiverPerson] is the receiver's
 * person as the app recorded it, where the device no longer holds its `deviceAdd`.
 *
 * The statements are in a session's order. With a [place], they are the next page of the repair
 * ([RepairPlace]): this device's tips of such a person that the ends do not show; the removals
 * the owed entries need; then the rest from after [RepairPlace.after], round to the start, of
 * the places the cycle has not held yet; at most [statementLimit] in all. The tips and the
 * removals take at most half of it where the rest has that many places left: they cannot crowd
 * the rest out; those that do not go in the page are of the rest. [Owed.place] is where the
 * repair stands after it.
 *
 * Reads the statements as a whole value, [endsToward]'s questions, headers by id along the walks,
 * at most [limit] + 1 of each chain walked, and the headers that come with each entry owed.
 * [giverState] as in [endsToward].
 */
fun owedByEnds(
    questions: GiveQuestions,
    receiver: Id,
    shown: Ends,
    limit: Int,
    statementLimit: Int,
    receiverPerson: Id? = null,
    giverState: GiverState = questions.giverState(),
    place: RepairPlace? = null,
): Owed {
    require(limit >= 0 && statementLimit >= 0) { "A limit is not negative." }
    val view = PeerView(giverState, receiver, receiverPerson)
    // A build below the minimum leaves nothing in a mailbox.
    if (!view.serves) return Owed(statements = emptyList(), entries = emptyList(), place = place)
    val walked = owedRows(questions, receiver, shown, limit, giverState)
    val headers = HashMap<Id, EntryHeader?>()
    val header = { id: Id -> headers.getOrPut(id) { questions.header(id)?.header } }
    val writers = walked.rows.flatMapTo(HashSet()) { id ->
        header(id)?.let { itemEntry(it, header, view).writers.values.filterNotNull() }.orEmpty()
    }
    // No entry owed, no removal named for one.
    val removals = if (walked.rows.isEmpty()) emptyMap() else view.removalsOf(writers)
    val lacking = lackingStatements(view, giverState.statementRows, shown, removals)
    val page = place?.let { repairPage(giverState, lacking, removals, it, statementLimit) }
    val statements = page?.first ?: lacking.take(statementLimit)
    return Owed(
        statements = statements,
        entries = walked.rows,
        behind = walked.behind,
        more = walked.more,
        moreStatements = lacking.size > statements.size,
        place = page?.second,
    )
}

/**
 * The next page of [owed] toward a receiver whose repair stands at [place] ([RepairPlace]), at
 * most [limit] statements, and where it stands after it. Half of [limit] is kept for the rest,
 * where the cycle has that many places of it left. The tips and removals that do not go in the
 * page are of the rest, in its order: those that never go (larger than an item) cannot keep a
 * later one out for good. A place whose statement this device no longer holds, which a session's
 * order cannot place, starts a new cycle from the start of the order.
 */
private fun repairPage(
    giverState: GiverState,
    owed: List<Id>,
    removals: Map<Id, List<Id>>,
    place: RepairPlace,
    limit: Int,
): Pair<List<Id>, RepairPlace> {
    val tips = giverState.statementRows.values.flatMapTo(HashSet()) { it.tips }
    val named = removals.values.flatMapTo(HashSet()) { it }
    val statements = giverState.statements.statements
    val order = sessionOrder(giverState.statements.account.host)
    val lacking = owed.sortedWith(compareBy(order) { statements.getValue(it) })
    val transitions = lacking.filter { id -> statements[id]?.raisedMinimum != null }
    val first = (transitions + lacking.filter { it in tips } + lacking.filter { it in named }).distinct()
    val at = place.takeIf { listOfNotNull(it.after, it.from).all(statements::containsKey) } ?: RepairPlace()
    // The places of the cycle not held yet, of the tips and removals too: those the head leaves out go with the rest.
    val open = if (at.done) emptyList() else notHeldYet(lacking, at, statements, order)
    val openSet = open.toHashSet()
    // Each extra priority id uses one place and frees at most one reserved place.
    // Once a prefix cannot fit, no longer prefix can fit either.
    var remaining = open.size
    var size = 0
    for (id in first) {
        if (id in openSet) remaining--
        if (size >= limit - minOf(remaining, limit / 2)) break
        size++
    }
    val head = first.take(size)
    val headSet = head.toHashSet()
    val due = open.filter { it !in headSet }
    val turn = due.take(limit - head.size)
    val done = at.done || turn.size == due.size
    return head + turn to RepairPlace(after = turn.lastOrNull() ?: at.after, from = at.from, done = done)
}

/**
 * Of [rest], in [order], the places the cycle of [place] has not held yet: from after
 * [RepairPlace.after] round to [RepairPlace.from], in that order. Each of the two is one of
 * [statements], those this device holds, or null for the start of the order.
 */
private fun notHeldYet(
    rest: List<Id>,
    place: RepairPlace,
    statements: Map<Id, Statement>,
    order: Comparator<Statement>,
): List<Id> {
    val after = place.after?.let(statements::getValue)
    val from = place.from?.let(statements::getValue)
    val past = { id: Id -> after == null || order.compare(statements.getValue(id), after) > 0 }
    val round = rest.filter(past) + rest.filterNot(past)
    // A cycle that held nothing yet holds the whole round.
    if (place.after == place.from) return round
    val upTo = { id: Id -> from != null && order.compare(statements.getValue(id), from) <= 0 }
    val wraps = after != null && from != null && order.compare(after, from) > 0
    return round.filter { id ->
        when {
            from == null -> past(id)
            after == null -> upTo(id)
            wraps -> past(id) || upTo(id)
            else -> past(id) && upTo(id)
        }
    }
}

/**
 * Everything the device of [giverState] may hand [receiver], a device that is not active
 * ([PeerView.isActive] false): what [owedByEnds] owes it for no ends shown and no entry, the
 * same ids in the same order. Read only the removals naming it ([GiverState.removalsNaming])
 * or its person ([GiverState.personRemovesOf]), each passed through [PeerView.mayHand].
 * Nothing from a giver below the minimum ([PeerView.serves]). [receiverPerson] as in
 * [owedByEnds]: its person where the giver holds no `deviceAdd` of it.
 */
fun owedNotActive(
    giverState: GiverState,
    receiver: Id,
    receiverPerson: Id? = null,
): List<Id> {
    val view = PeerView(giverState, receiver, receiverPerson)
    require(!view.isActive) { "The receiver is an active device." }
    if (!view.serves) return emptyList()
    val removals = giverState.removalsNaming(receiver) + view.person?.let(giverState::personRemovesOf).orEmpty()
    return removals
        .filter(view::mayHand)
        .sortedWith(sessionOrder(giverState.statements.account.host))
        .map { it.id }
}

/**
 * An entry as an item carries it: the headers that come with it, and whose removals the item
 * names for it.
 *
 * @property named the headers [entry] names in `replaces`, and the ones those name, void ones
 * included, each only where [PeerView.mayHand] allows; none with an entry of a private part, and
 * none of a private part. An item stands alone: every one of them, whatever else is owed.
 * @property writers by id, the person whose device wrote [entry] and each of [named], where the
 * giver can tell it: the item names the removals of each, and the host's.
 */
private class ItemEntry(
    val entry: EntryHeader,
    val named: List<EntryHeader>,
    val writers: Map<Id, Id?>,
)

/** [entry] as an item carries it to the receiver of [view], its headers read by [header]. */
private fun itemEntry(
    entry: EntryHeader,
    header: (Id) -> EntryHeader?,
    view: PeerView,
): ItemEntry {
    val named = namedClosure(entry, header, view, view::mayHand, { false }, exclude = emptySet())
    val writers = LinkedHashMap<Id, Id?>()
    (listOf(entry) + named).forEach { writers[it.id] = view.writerOf(it) }
    return ItemEntry(entry, named, writers)
}

// ---------------------------------------------------------------------------- items

/**
 * One item to leave: its [bundle], and the owed ids it holds, which the caller ticks off once
 * the item is left.
 */
data class LeftItem(
    val bundle: Bundle,
    val statements: List<Id>,
    val entries: List<Id>,
)

/**
 * What a giver leaves one receiver. Every owed id is in exactly one of [items], [bySession] and
 * [notLeft]: the caller ticks each off.
 *
 * @property items the bundles of the items, the first with the giver's ends where they fit.
 * @property bySession owed ids that do not fit an item, an entry with its payload, its
 * `deviceAdd`, every header that comes with it and the removals it names, or a statement: they
 * go by session.
 * @property notLeft owed ids the receiver may not be handed, or that the device no longer holds,
 * its bytes included.
 * @property endsLeft the giver's ends toward the receiver are in an item; `false` where there are
 * none, they were not asked for, or they do not fit one item.
 * @property asksLeft the statement asks an item holds, in the first; empty where none were given.
 */
data class Leaving(
    val items: List<LeftItem>,
    val bySession: List<Id>,
    val notLeft: List<Id>,
    val endsLeft: Boolean,
    val asksLeft: List<Id> = emptyList(),
    /** Authorized notices that still need delivery on a larger queue. */
    val blockedBySize: List<Id> = emptyList(),
)

/**
 * The items the device of [questions] leaves [receiver] of what is owed to it: [statements] and
 * [entries], by id. As few items as hold them, each at most [MAILBOX_SIGNED_LIMIT] as signed: the
 * statements first, in a session's order; then the entries, in the order given, each with its
 * payload where held, the `deviceAdd` of its `dev`, and every header it names that the receiver
 * may be handed, each with its `deviceAdd` ([itemEntry]; a header without a `deviceAdd` on the
 * giver is left out, and so is one the same item carries as an entry of its own). An item stands
 * alone: a header two entries of it name comes with each. It carries each `deviceAdd` once, and
 * an entry is counted with those the item does not carry yet. An item of entries names every
 * removal of the host and of each writer that the giver holds, never cut short; an item of
 * statements alone names none. An entry that does not fit an item whole, with all that comes with
 * it and what it names, goes by session, as does a statement larger than an item holds. [asks],
 * the statements the giver asks the receiver for, at most [STATEMENT_ASKS_LIMIT] of them, go in
 * the first item where they fit beside what it holds, or in an item of their own before the rest:
 * also where nothing is owed. With [withEnds], the giver's ends toward the receiver
 * ([endsToward]) go in the first item, or in an item of their own before the rest where they do
 * not fit it: also where nothing is owed.
 *
 * The grants that go before a removal among [statements] ([PeerView.grantsBefore]) go too, among
 * them or not; one larger than an item does not, and the removal goes without it. A grant that is
 * not among them is no owed id, and [Leaving] does not name it.
 *
 * The fitting is [toBundles]'s, to one message. What [MailboxItems.make] then makes of a bundle
 * is never larger than an item. [receiverPerson] as in [owedByEnds].
 *
 * A giver whose build is below the account's minimum version ([PeerView.serves]) leaves nothing
 * owed: every id is [Leaving.notLeft], and only its asks and its ends go, where [withEnds] asks
 * for them. [giverState] as in [endsToward].
 */
// What is owed and three choices; a giver that leaves nothing returns early.
@Suppress("LongParameterList", "ReturnCount")
fun leaveItems(
    questions: GiveQuestions,
    bytes: ObjectBytes,
    receiver: Id,
    statements: List<Id>,
    entries: List<Id>,
    withEnds: Boolean = true,
    receiverPerson: Id? = null,
    giverState: GiverState = questions.giverState(),
    asks: List<Id> = emptyList(),
    budget: MailboxBudget = MailboxBudget.Full,
): Leaving {
    val held = giverState.statements
    val giver = held.device ?: return Leaving(emptyList(), emptyList(), (statements + entries).distinct(), false)
    val view = PeerView(giverState, receiver, receiverPerson)
    if (!view.serves) {
        return endsAlone(
            questions,
            giverState,
            giver,
            receiver,
            (statements + entries).distinct(),
            withEnds,
            asks,
            budget,
        )
    }
    val holdings = held.asHoldings
    val notLeft = mutableListOf<Id>()
    val asked = statements.distinct()
        .mapNotNull { id -> holdings.statement(id)?.takeIf(view::mayHand).also { if (it == null) notLeft += id } }
    val before = view.grantsBefore(asked.mapTo(HashSet()) { it.id }).mapNotNull(holdings::statement)
    val (changes, ordinary) = (asked + before).distinctBy { it.id }
        .sortedWith(view.order)
        .partition { it.raisedMinimum != null }
    val headers = HashMap<Id, EntryHeader?>()
    val header = { id: Id -> headers.getOrPut(id) { questions.header(id)?.header } }
    val owedEntries = entries.distinct()
        .mapNotNull { id -> header(id)?.takeIf(view::mayHand).also { if (it == null) notLeft += id } }
    val writers = LinkedHashMap<Id, Id?>()
    val rows = owedEntries.map { entry ->
        val item = itemEntry(entry, header, view)
        writers += item.writers
        EntryRow(
            entry = entry.id,
            payload = questions.payload(entry.id) == PayloadState.Held,
            deviceAdd = entry.device.takeIf(view::holdsDeviceAdd),
            named = item.named.map { NamedRow(it.id, it.device.takeIf(view::holdsDeviceAdd)) },
        )
    }
    val handOver = HandOver(
        basis = Basis.of(held),
        host = held.account.host,
        statements = ordinary.map { it.id },
        entries = rows,
        payloads = emptyList(),
        asks = emptyList(),
        writers = writers,
        // Only the rows of entries name removals ([toBundles]): an item of statements alone names none.
        removals = if (rows.isEmpty()) emptyMap() else view.removalsOf(writers.values.filterNotNullTo(HashSet())),
    )
    val fitted = handOver.fitBundles(bytes, budget.packing())
    val owed = (asked.map { it.id } + rows.map { it.entry }).toHashSet()
    notLeft += fitted.gone.filter { it in owed }
    val acct = held.account.host
    val size = { bundle: Bundle -> MailboxItems.signedSize(wide(acct), wide(giver), wide(receiver), bundle) }
    val ends = if (withEnds) endsToward(questions, receiver, giverState) else Ends.None
    val leaving = fitted.leaving(owed, notLeft, size, budget.signedLimit)
    val data = withEnds(withAsks(leaving, asks, size, budget), ends, size, budget)
        .withVaultIcon(view, bytes, size, budget.signedLimit)
    return data.withSettings(changes.filterIsInstance<Settings>(), bytes, size, budget.signedLimit)
}

/**
 * Measure the complete item including all dependencies before committing its ids to mail. Of what
 * the items hold and of what does not fit, only the ids of [owed] are said.
 */
private fun Fitted.leaving(
    owed: Set<Id>,
    notLeft: List<Id>,
    size: (Bundle) -> Int,
    limit: Int,
): Leaving {
    val bySession = dropped.filterTo(mutableListOf()) { it in owed }
    val items = bundles.mapNotNull { one ->
        val bundle = standingAlone(one.bundle)
        val item = LeftItem(bundle, one.ids.statements.filter { it in owed }.distinct(), one.ids.entries)
        when {
            bundle == Bundle() -> null
            size(bundle) > limit -> null.also { bySession += item.statements + item.entries }
            else -> item
        }
    }
    // A statement that went in one item and beside a row of another, too large, went.
    val inItems = items.flatMapTo(HashSet()) { it.statements + it.entries }
    return Leaving(items, bySession.filter { it !in inItems }.distinct(), notLeft, endsLeft = false)
}

/** Only the item carrying the current owner decision may include its image. A live session can supply it later. */
private fun Leaving.withVaultIcon(
    view: PeerView,
    bytes: ObjectBytes,
    size: (Bundle) -> Int,
    limit: Int,
): Leaving {
    val item = view.statements.vaultIcon
        ?.takeIf { it.icon?.record != null && view.mayHandVaultIcon() }
        ?.let { decision -> items.firstOrNull { decision.id in it.statements } }
        ?: return this
    val bundle = bytes.vaultIcon()?.let { item.bundle.copy(icons = listOf(it)) }
    return if (bundle != null && size(bundle) <= limit) {
        copy(items = items.map { if (it === item) it.copy(bundle = bundle) else it })
    } else {
        this
    }
}

private fun Leaving.withSettings(
    changes: List<Settings>,
    bytes: ObjectBytes,
    size: (Bundle) -> Int,
    limit: Int,
): Leaving {
    if (changes.isEmpty()) return this
    val notLeft = notLeft.toMutableList()
    // Each transition must be understandable without the data it enables.
    val blocked = mutableListOf<Id>()
    val notices = changes.sortedBy { it.version }.mapNotNull { change ->
        val statement = bytes.statement(change.id)
        if (statement == null) {
            notLeft += change.id
            null
        } else {
            val notice = Bundle(statements = listOf(statement))
            val signed = size(notice)
            when {
                signed <= limit -> LeftItem(notice, listOf(change.id), emptyList())
                signed <= MAILBOX_SIGNED_LIMIT -> null.also { blocked += change.id }
                else -> null.also { notLeft += change.id }
            }
        }
    }
    return copy(items = notices + items, notLeft = notLeft, blockedBySize = blocked)
}

/**
 * The letter the device of [questions] leaves [receiver], a device that is not active: one item
 * that stands alone, of what it may be handed ([owedNotActive]). Its removals go in a session's
 * order, the host's first. Each goes in if the signed item stays within [budget]. Any one
 * removal stops the device. If none fits, [Leaving.blockedBySize] names only removals a larger,
 * compliant queue could deliver. Each fits an item alone unless a modified app signed it. A
 * removal whose bytes the giver no longer holds is not left either. No ends go to an inactive
 * device. A giver below the minimum sends nothing ([PeerView.serves]). [receiverPerson] as in
 * [owedByEnds]; [giverState] as in [endsToward].
 */
fun letterItems(
    questions: GiveQuestions,
    bytes: ObjectBytes,
    receiver: Id,
    receiverPerson: Id? = null,
    giverState: GiverState = questions.giverState(),
    budget: MailboxBudget = MailboxBudget.Full,
): Leaving {
    val held = giverState.statements
    val owed = owedNotActive(giverState, receiver, receiverPerson)
    val giver = held.device
    if (giver == null || owed.isEmpty()) return Leaving(emptyList(), emptyList(), owed, endsLeft = false)
    val acct = held.account.host
    val size = { joined: List<PublicBytes> ->
        MailboxItems.signedSize(wide(acct), wide(giver), wide(receiver), Bundle(statements = joined))
    }
    val statements = mutableListOf<PublicBytes>()
    val fitted = mutableListOf<Id>()
    var used = size(statements)
    val blocked = mutableListOf<Id>()
    // The shortest that did not fit: the item only grows, so none as long fits later.
    var shortestLeft = Int.MAX_VALUE
    // First fit: one that does not fit, or is no longer held, is not left, and keeps none after it out.
    val stillHeld = owed.asSequence().mapNotNull { id -> bytes.statement(id)?.let { id to it } }
    for ((id, statement) in stillHeld) {
        // It adds at least its own bytes: one that cannot fit is not made into an item to measure.
        val tried = statement.size.takeIf { used + it <= budget.signedLimit && it < shortestLeft }
        val next = tried?.let { size(statements + statement) }
        if (next != null && next <= budget.signedLimit) {
            statements += statement
            fitted += id
            used = next
        } else {
            if (fitted.isEmpty() && budget.fitsLargerQueue(statement, size)) blocked += id
            if (tried != null) shortestLeft = tried
        }
    }
    val item = LeftItem(Bundle(statements = statements), fitted, emptyList())
    val notLeft = fitted.toHashSet().let { left -> owed.filter { it !in left } }
    return Leaving(
        listOf(item).filter { fitted.isNotEmpty() },
        emptyList(),
        notLeft,
        endsLeft = false,
        blockedBySize = blocked.takeIf { fitted.isEmpty() }.orEmpty(),
    )
}

private fun MailboxBudget.fitsLargerQueue(
    statement: PublicBytes,
    size: (List<PublicBytes>) -> Int,
): Boolean = signedLimit < MAILBOX_SIGNED_LIMIT && statement.size <= MAILBOX_SIGNED_LIMIT &&
    size(listOf(statement)) <= MAILBOX_SIGNED_LIMIT

/**
 * What a giver below the account's minimum leaves [receiver]: nothing of
 * [owed]; its [asks], since it still asks for what it lacks; and its ends where [withEnds] asks
 * for them, since it still shows what it holds.
 */
@Suppress("LongParameterList") // The state, the two devices, what is owed, whether the ends go and the asks.
private fun endsAlone(
    questions: GiveQuestions,
    giverState: GiverState,
    giver: Id,
    receiver: Id,
    owed: List<Id>,
    withEnds: Boolean,
    asks: List<Id>,
    budget: MailboxBudget,
): Leaving {
    val nothing = Leaving(emptyList(), emptyList(), owed, endsLeft = false)
    val ends = if (withEnds) endsToward(questions, receiver, giverState) else Ends.None
    val acct = giverState.statements.account.host
    val size = { bundle: Bundle -> MailboxItems.signedSize(wide(acct), wide(giver), wide(receiver), bundle) }
    return withEnds(withAsks(nothing, asks, size, budget), ends, size, budget)
}

/**
 * [leaving] with [asks], at most [STATEMENT_ASKS_LIMIT] of them as asks of kind 3: in its first
 * item where they fit beside what it holds, or a fitting prefix in an item of their own.
 */
private fun withAsks(
    leaving: Leaving,
    asks: List<Id>,
    size: (Bundle) -> Int,
    budget: MailboxBudget,
): Leaving {
    val ids = asks.distinct().take(STATEMENT_ASKS_LIMIT)
    if (ids.isEmpty()) return leaving
    val rows = ids.map { Ask(AskKind.Statement, it) }
    val first = leaving.items.firstOrNull()
    val joined = first?.copy(bundle = first.bundle.copy(asks = first.bundle.asks + rows))
    return if (joined != null && size(joined.bundle) <= budget.signedLimit) {
        leaving.copy(items = listOf(joined) + leaving.items.drop(1), asksLeft = ids)
    } else {
        // Keep unsent asks due. The caller records only the asks of successful PUTs.
        var count = rows.size
        while (count > 0 && size(Bundle(asks = rows.take(count))) > budget.signedLimit) count /= 2
        if (count == 0) {
            leaving
        } else {
            val alone = LeftItem(Bundle(asks = rows.take(count)), emptyList(), emptyList())
            leaving.copy(items = listOf(alone) + leaving.items, asksLeft = ids.take(count))
        }
    }
}

/** [leaving] with [ends] in its first item, or in an item of their own before it, where they fit one. */
private fun withEnds(
    leaving: Leaving,
    ends: Ends,
    size: (Bundle) -> Int,
    budget: MailboxBudget,
): Leaving {
    if (ends.isEmpty) return leaving
    val first = leaving.items.firstOrNull()
    val joined = first?.copy(bundle = first.bundle.copy(ends = ends))
    val alone = LeftItem(Bundle(ends = ends), emptyList(), emptyList())
    return when {
        joined != null && size(joined.bundle) <= budget.signedLimit ->
            leaving.copy(items = listOf(joined) + leaving.items.drop(1), endsLeft = true)

        size(alone.bundle) <= budget.signedLimit ->
            leaving.copy(items = listOf(alone) + leaving.items, endsLeft = true)

        else -> leaving
    }
}

/**
 * [bundle] as an item that stands alone: each entry carries every header it names, but those the
 * same item carries as an entry of their own. A receiver that cannot open one entry refuses what
 * comes with it there, and another entry that names the same header still carries it.
 */
private fun standingAlone(bundle: Bundle): Bundle {
    val rows = bundle.entries.mapTo(HashSet()) { it.header }
    val entries = bundle.entries.map { row -> row.copy(named = row.named.filter { it.header !in rows }) }
    return bundle.copy(entries = entries)
}

/**
 * An id as the format writes it, for a size: an id of fewer bytes, which only a test's values
 * have, is counted as 32.
 */
private fun wide(id: Id): Id {
    val bytes = id.toByteArray()
    return if (bytes.size >= ID_BYTES) id else Id.of(ByteArray(ID_BYTES - bytes.size) + bytes)
}

private const val ID_BYTES = 32

// ---------------------------------------------------------------------------- taking

/**
 * The `deviceAdd` of [giver] that the device of [statements] holds, counting or kept beside a
 * header: an item of [giver] is read by it. Null where it holds none: such an item is not read
 * at all. The giver is authenticated once, by the statements held before
 * any statement of the item is taken; [takeItem] then judges what the item holds and does not
 * look it up again.
 */
fun mailboxGiver(
    statements: StatementsHeld,
    giver: Id,
): DeviceAdd? = statements.asHoldings.statement(giver) as? DeviceAdd

/**
 * What a receiver made of an item it read: [taken], the item's bundle judged as a session's
 * ([takeBundle]), where what waits waits with its giver and the removals the item named; and
 * [shown], what the giver showed it holds, its ends, which the app keeps as that giver's for
 * [owedByEnds]. Of a giver that is not an active device of the receiver's own person, [shown]
 * leaves out the chains of a private part.
 */
data class ItemTaken(
    val taken: BundleTaken,
    val shown: Ends,
)

/**
 * Takes what an item that [giver] left holds but its statements, as [takeBundle] takes a session's
 * bundle, after [takeStatements] took its statements and the app wrote what that gave. [bundle] is
 * the item's bundle as the app read it, and [shown] its ends. The caller read the item: it checked
 * the signature under the keys of [mailboxGiver], by the statements it held before it took any of the
 * item's, and the item is judged by what it holds, even where a statement of the item made the
 * giver's `deviceAdd` void since. Two things differ from a session: the giver need not be active; and
 * of a private part an object is taken only where the giver is, by the device's state now, after the
 * item's statements, an active device of its own person, and is otherwise refused
 * ([IntakeAnswer.NotOwn]) while the rest of the item is judged. Then the chains of a private part are
 * left out of [ItemTaken.shown].
 *
 * The intake asks [share] as [takeBundle] does. An item's sender is the device that signed it,
 * [giver]: the [Intake] for the item is made with it, by the statements held before any of the
 * item's were taken, and counts what the item brings, its records with it ([Intake.records]).
 */
fun takeItem(
    questions: GiveQuestions,
    giver: Id,
    bundle: ArrivedBundle,
    shown: Ends = Ends.None,
    share: IntakeShare = IntakeShare.Unlimited,
    asked: Set<Id> = emptySet(),
): ItemTaken {
    val taken = takeBundle(questions, giver, bundle, share, asked)
    val statements = questions.statements()
    val own = shown.chains.isEmpty() || statements.state.isActiveDeviceOf(giver, statements.person)
    if (own) return ItemTaken(taken, shown)
    val holdings = statements.asHoldings
    val chains = shown.chains.filterKeys { holdings.privatePartOf(holdings.collectionOfAuth(it.auth)) == null }
    return ItemTaken(taken, Ends.of(shown.statements, chains))
}
