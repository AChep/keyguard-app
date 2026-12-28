package com.artemchep.keyguard.provider.nativeaccount.host

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.toAccess
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.CutOffsLeftOut
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.LeftOut
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.grantRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.isRekeyNeeded
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore

/**
 * What a guest, [person], may do with [collection] from now on, whatever they may now: view it,
 * edit it, or, where [level] is null, nothing.
 */
data class NativeAccessChange(
    val collection: Id,
    val person: Id,
    val level: GrantLevel?,
)

/**
 * The statements of a change and what they leave, as the host saw them. The command signs only
 * if they still are what it would sign. The mark lives only for the duration of the confirmation.
 */
@ConsistentCopyVisibility
data class NativeAccessMark internal constructor(
    private val change: NativeAccessChange,
    private val names: NativeAccessNames,
    private val from: AccessLevel?,
    private val grants: Boolean,
    private val revokes: List<NativeRemovalMark>,
    private val rekeys: Boolean,
) {
    override fun toString(): String = "NativeAccessMark"
}

/** The names a change is shown with: a name changed since asks the host again. */
internal data class NativeAccessNames(
    val person: String?,
    val collection: String?,
)

/**
 * What a change of one guest's access to one collection would sign now, for a screen to show
 * before the host approves it. It holds no secret.
 *
 * @property mark of the statements: the command takes it, and signs nothing where it would sign
 * others then.
 * @property personName the guest's name, where the device has one.
 * @property collectionName the collection's name, where the device has one.
 * @property from what the guest may do with the collection now; null where nothing.
 * @property removal what the `revoke` statements of the change take away, all of them as one
 * removal; null where it signs none, so that it only adds access. Of its `devices`, each of the
 * guest's is there once, with the newest change this device holds from it under any of the
 * grants. Its `mayKeep` is empty where the guest reads on: only a change that ends their access
 * leaves them a copy. Its `readersAfter` is who reads the collection after the whole change. Its
 * `target` and `mark` are those of the last `revoke` alone: a command takes [mark] of this preview.
 * @property rekeys `rekey` statements follow in the same command.
 */
data class NativeAccessPreview(
    val change: NativeAccessChange,
    val mark: NativeAccessMark,
    val personName: String?,
    val collectionName: String?,
    val from: AccessLevel?,
    val removal: NativeRemovalPreview?,
    val rekeys: Boolean,
)

/** What asking for the preview of a change of access gives. */
sealed interface NativeAccessPreviewAnswer {
    data class Ready(val preview: NativeAccessPreview) : NativeAccessPreviewAnswer

    /** The account is not there, or another build made it. */
    data object NoAccount : NativeAccessPreviewAnswer

    /** The guest has that access already: there is nothing to sign. */
    data object Unchanged : NativeAccessPreviewAnswer

    /** Nothing would be signed, for [reason]. */
    data class Refused(val reason: StatementRefusal) : NativeAccessPreviewAnswer
}

/**
 * The statements of [change], in the order they are signed: a `grant` where [grants], then
 * [revokes]. Each is planned from the state the ones before it leave.
 */
internal class NativeAccessPlan(
    val change: NativeAccessChange,
    val names: NativeAccessNames,
    val from: AccessLevel?,
    val grants: Boolean,
    val revokes: List<Revoke>,
    val rekeys: Boolean,
) {
    /**
     * A `revoke` of [plan], planned from [held], which leaves [outcome]. The plans after it name
     * it by [standIn].
     */
    class Revoke(
        val standIn: Id,
        val held: StatementsHeld,
        val plan: RemovalPlan,
        val outcome: NativeRemovalOutcome,
    )

    /** The person has the access already. */
    val isEmpty: Boolean get() = !grants && revokes.isEmpty()

    val mark: NativeAccessMark
        get() = NativeAccessMark(change, names, from, grants, revokes.map { it.plan.mark(it.outcome) }, rekeys)
}

/**
 * Plans [change] from the statements [store] holds. Access goes up by a `grant` alone. It goes
 * down to viewing by a `grant` to view, unless a live one lets them view already, and then a
 * `revoke` of every live grant to edit: the grant comes first, so that the guest reads all along.
 * It ends by a `revoke` of every live grant of the person on the collection: one left would leave
 * them the access. Every reason to refuse a `grant` refuses a change too, whatever it signs.
 */
@Suppress("ReturnCount") // Refused before anything is planned, or at the first `revoke` that is.
internal fun accessPlan(
    database: Database,
    store: NativeAccountStore,
    hosts: HostStatementWriter,
    crypto: NativeAccountCrypto,
    change: NativeAccessChange,
): Planned<NativeAccessPlan> {
    val (collection, person, level) = change
    var held = store.statements()
    var withSecret = store.storedKeys()
    val state = store.giverState().state
    val refusal = when (val refusal = grantRefusal(held, collection, person)) {
        // The person is there or was, and so is the collection: say which one is gone.
        StatementRefusal.GivesNothing if state.people[person] != true -> StatementRefusal.NoSuchPerson

        StatementRefusal.GivesNothing -> StatementRefusal.NoSuchCollection

        else -> refusal
    }
    if (refusal != null) return Planned.Refused(refusal)

    val live = state.liveGrants { it.person == person && it.collection == collection }
    val grants = level != null && live.none { it.level == level }
    val ended = live.filter { level == null || it.level > level }
    if (level != null && grants) {
        val after = grantStandIn(hosts, held, withSecret, collection, person, level, crypto)
        held = after.held
        withSecret = after.withSecret
    }
    val revokes = ended.map { grant ->
        val target = RemovalTarget.Revoke(grant.id)
        val plan = when (val planned = hosts.plan(store.asking(held), target)) {
            is Planned.Refused -> return planned
            is Planned.Ready -> planned.plan
        }
        val after = removalStandIn(held, withSecret, plan, crypto)
        NativeAccessPlan.Revoke(after.id, held, plan, removalOutcome(held, after, plan)).also {
            held = after.held
            withSecret = after.withSecret
        }
    }
    return Planned.Ready(
        NativeAccessPlan(
            change = change,
            names = NativeAccessNames(store.personName(person), store.collectionName(database, collection)),
            from = state.accessOf(person, collection),
            grants = grants,
            revokes = revokes,
            rekeys = isRekeyNeeded(held, withSecret),
        ),
    )
}

/** The questions of [this] store as they will be once it holds [held]. */
internal fun NativeAccountStore.asking(held: StatementsHeld): GiveQuestions = object : GiveQuestions by this {
    override fun statements(): StatementsHeld = held
}

/** The preview of [plan], planned from what [store] holds inside the caller's transaction. */
internal fun accessPreview(
    database: Database,
    store: NativeAccountStore,
    plan: NativeAccessPlan,
): NativeAccessPreview = NativeAccessPreview(
    change = plan.change,
    mark = plan.mark,
    personName = plan.names.person,
    collectionName = plan.names.collection,
    from = plan.from,
    removal = plan.revokes
        .map { removalPreview(database, store, it.held, it.plan, it.outcome) }
        .reduceOrNull(NativeRemovalPreview::then),
    rekeys = plan.rekeys,
)

/**
 * [this] removal and [next], signed right after it and planned from what it leaves, as one:
 * each device once, with the newest change held from it; who reads afterwards is what the last
 * one says, and so is who still waits for a key.
 */
private fun NativeRemovalPreview.then(next: NativeRemovalPreview): NativeRemovalPreview {
    val readers = next.readersAfter.values.flatten().toSet()
    return next.copy(
        devices = (devices + next.devices)
            .groupBy { it.device }
            .map { (_, same) -> same.maxWith(compareBy({ it.arrivedAt }, { it.newest })) }
            .sortedBy { it.device },
        notReceived = (notReceived + next.notReceived).distinct().sortedWith(compareBy({ it.device }, { it.entry })),
        mayKeep = (mayKeep + next.mayKeep).distinct().sorted(),
        leftOut = LeftOut(
            keyboxes = (leftOut.keyboxes + next.leftOut.keyboxes).distinct().filter { it in readers }.sorted(),
            declarations = (leftOut.declarations + next.leftOut.declarations).distinct().sorted(),
            cutOffs = CutOffsLeftOut(
                chains = leftOut.cutOffs.chains + next.leftOut.cutOffs.chains,
                ends = (leftOut.cutOffs.ends + next.leftOut.cutOffs.ends).sorted(),
                earlier = (leftOut.cutOffs.earlier + next.leftOut.cutOffs.earlier).sorted(),
            ),
            devices = (leftOut.devices + next.leftOut.devices).distinct().sorted(),
        ),
        emptyChains = emptyChains + next.emptyChains,
    )
}

/**
 * [this] plan as it is once the statements it was planned after are signed: [signed] gives the
 * id of each by the id that stood in for it.
 */
internal fun RemovalPlan.after(signed: Map<Id, Id>): RemovalPlan = copy(
    keys = keys.copy(
        newKeys = keys.newKeys.map { key -> key.copy(after = key.after.map { signed[it] ?: it }.sorted()) },
    ),
)

/** The guest has the access of [change], no more and no less. */
internal fun NativeAccountStore.hasAccess(change: NativeAccessChange): Boolean =
    giverState().state.accessOf(change.person, change.collection) == change.level?.toAccess()
