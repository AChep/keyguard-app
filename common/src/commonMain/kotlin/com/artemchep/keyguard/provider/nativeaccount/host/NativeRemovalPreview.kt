package com.artemchep.keyguard.provider.nativeaccount.host

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.NativeEntry
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.LeftOut
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.isRekeyNeeded
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.time.Instant

/**
 * The plan and outcome the host confirmed. The command signs only if they still match the
 * preview. The mark lives only for the duration of the confirmation.
 */
@ConsistentCopyVisibility
data class NativeRemovalMark internal constructor(
    private val plan: RemovalPlan,
    private val outcome: NativeRemovalOutcome,
) {
    override fun toString(): String = "NativeRemovalMark"
}

/**
 * A device a removal's cut-offs concern: of [person], with [newest], the entry this device
 * holds from it in a chain the removal covers that arrived last, and when it [arrivedAt]; both
 * null where this device holds no such entry, so that nothing it wrote there counts once the
 * removal does.
 */
data class NativeCutDevice(
    val device: Id,
    val person: Id,
    val newest: Id?,
    val arrivedAt: Instant?,
)

/**
 * A change inside a removal's cut-offs whose value never arrived: this device holds the header
 * of [entry], written by [device], and not its payload, so its fields show as not received,
 * and may never be. Of [item] in [collection], as the rules place it.
 */
data class NativeValueNotReceived(
    val entry: Id,
    val device: Id,
    val collection: Id?,
    val item: Id?,
)

/**
 * What a removal would be, signed now from this device's state, for a screen to show before the
 * host enters the app password. It holds no secret.
 *
 * @property mark of the plan: the command takes it, and signs nothing where the plan it makes
 * then has another one.
 * @property devices each device the cut-offs concern, by id: of a `revoke`, the person's
 * devices whose `deviceAdd` counts and those that wrote under the grant; of a `personRemove`,
 * the person's; of a `deviceCut`, the one.
 * @property notReceived the changes inside the cut-offs whose values never arrived, by device
 * and entry.
 * @property mayKeep the collections the removed side reads now and stops reading, of which it
 * may keep a copy: of a `revoke`, its collection unless another live grant
 * gives the person it too; of a `personRemove`, every collection the person reads. Of a
 * `deviceCut`, every collection the device's person reads: an upper bound on what that one
 * device holds, which may never have been handed some of them.
 * @property readersAfter of each collection the removal renews the key of, by id, the people
 * who read it once the removal counts, sorted, the host among them: those who are sealed the
 * new key, in the removal or in a `rekey` after it.
 * @property leftOut what the plan leaves out to fit one mailbox item.
 * @property emptyChains the chains the removal covers in which this device holds nothing it
 * can name: nothing of them counts once it does.
 * @property rekeys `rekey` statements follow the removal in the same command: the module asks
 * for one of the state the removal leaves, for what it leaves out or for what this device owed
 * before.
 * @property enrolsAnother of a `deviceCut`, the device's person stays, and their person key
 * can enrol another device: only removing the person keeps them out.
 */
data class NativeRemovalPreview(
    val target: RemovalTarget,
    val mark: NativeRemovalMark,
    val devices: List<NativeCutDevice>,
    val notReceived: List<NativeValueNotReceived>,
    val mayKeep: List<Id>,
    val readersAfter: Map<Id, List<Id>>,
    val leftOut: LeftOut,
    val emptyChains: List<ChainId>,
    val rekeys: Boolean,
    val enrolsAnother: Boolean,
)

/** What asking for a removal's preview gives. */
sealed interface NativeRemovalPreviewAnswer {
    data class Ready(val preview: NativeRemovalPreview) : NativeRemovalPreviewAnswer

    /** The account is not there, or another build made it. */
    data object NoAccount : NativeRemovalPreviewAnswer

    /** An owner device already cut off this registration. */
    data object AlreadyCut : NativeRemovalPreviewAnswer

    /** No removal would be signed, for [reason]: the module's writer refuses to plan it. */
    data class Refused(val reason: StatementRefusal) : NativeRemovalPreviewAnswer

    /**
     * No removal would be signed: it is a `deviceCut` of this very device, which would stop it
     * before any other device could hear of the cut. A device leaves an account by the command
     * a person removes a device of their own with (`NativeHostStatements.removeDevice`).
     */
    data object CutsItself : NativeRemovalPreviewAnswer
}

/**
 * What a removal leaves, beside its plan, that the preview tells and the mark covers: read off
 * the state it is planned from with a statement of the plan counting beside it.
 *
 * @property readersAfter see [NativeRemovalPreview.readersAfter].
 * @property mayKeep see [NativeRemovalPreview.mayKeep].
 * @property rekeys see [NativeRemovalPreview.rekeys].
 */
internal data class NativeRemovalOutcome(
    val readersAfter: Map<Id, List<Id>>,
    val mayKeep: List<Id>,
    val rekeys: Boolean,
)

/**
 * A change in the statement's predecessors or encoded size alone does not change what the
 * host confirmed. Compare everything else, including the outcome shown in the preview.
 */
internal fun RemovalPlan.mark(outcome: NativeRemovalOutcome): NativeRemovalMark = NativeRemovalMark(
    plan = decided(),
    outcome = outcome,
)

/** What of [this] plan the host decides: all but the statement's predecessors and its size. */
internal fun RemovalPlan.decided(): RemovalPlan = copy(prev = emptyList(), size = 0)

/**
 * What a removal of [plan] leaves ([NativeRemovalOutcome]), planned from [held]: read off
 * [after], what the device holds once the command took it ([removalStandIn]). So "do `rekey`
 * statements follow" is the very question the command asks then (`write.isRekeyNeeded`).
 */
internal fun removalOutcome(
    held: StatementsHeld,
    after: NativeStandIn,
    plan: RemovalPlan,
): NativeRemovalOutcome {
    val before = AccountState.of(held.holdings())
    val state = AccountState.of(after.held.holdings())
    val renewed = (plan.keys.newKeys.map { it.collection } + plan.leftOut.declarations).distinct().sorted()
    return NativeRemovalOutcome(
        readersAfter = renewed.associateWith { collection ->
            state.access.keys.filter { it.collection == collection }.map { it.person }.distinct().sorted()
        },
        mayKeep = RemovedSide.of(before, plan.target).mayKeep,
        rekeys = isRekeyNeeded(after.held, after.withSecret),
    )
}

/**
 * The preview of [plan], planned from [held], [store]'s statements inside the caller's
 * transaction (with the `deviceRemove` of a lost report standing in, [withLostReport]), with
 * the [outcome] it leaves: what it says, and what this device holds of the chains it covers.
 */
internal fun removalPreview(
    database: Database,
    store: NativeAccountStore,
    held: StatementsHeld,
    plan: RemovalPlan,
    outcome: NativeRemovalOutcome,
): NativeRemovalPreview {
    val state = AccountState.of(held.holdings())
    val removed = RemovedSide.of(state, plan.target)
    val covered = (plan.cuts.map { it.chain } + plan.emptyChains + plan.leftOut.cutOffs.chains).distinct()
    val rows = covered.associateWith { chain ->
        database.nativeEntryQueries
            .getByChain(store.accountId, chain.device.toByteArray(), chain.auth.toByteArray())
            .executeAsList()
    }
    val held = rows.values.flatten()
    val devices = (removed.devices + covered.map { it.device }).distinct().sorted().map { device ->
        val newest = held.filter { Id.of(it.dev) == device }
            .maxWithOrNull(compareBy<NativeEntry> { it.receivedAt }.thenBy { Id.of(it.entryId) })
        NativeCutDevice(
            device = device,
            person = (state.counting[device] as? DeviceAdd)?.by ?: removed.person,
            newest = newest?.let { Id.of(it.entryId) },
            arrivedAt = newest?.let { Instant.fromEpochMilliseconds(it.receivedAt) },
        )
    }
    val notReceived = plan.cuts
        .flatMap { cut -> inside(cut.entries, rows[cut.chain].orEmpty()) }
        .filter { row -> row.payloadHash.isNotEmpty() && store.payload(Id.of(row.entryId)) == PayloadState.Absent }
        .map { row ->
            NativeValueNotReceived(
                entry = Id.of(row.entryId),
                device = Id.of(row.dev),
                collection = row.collection?.let(Id::of),
                item = row.item?.let(Id::of),
            )
        }
        .sortedWith(compareBy({ it.device }, { it.entry }))
    return NativeRemovalPreview(
        target = plan.target,
        mark = plan.mark(outcome),
        devices = devices,
        notReceived = notReceived,
        mayKeep = outcome.mayKeep,
        readersAfter = outcome.readersAfter,
        leftOut = plan.leftOut,
        emptyChains = plan.emptyChains,
        rekeys = outcome.rekeys,
        enrolsAnother = plan.target is RemovalTarget.DeviceCut && state.people[removed.person] == true,
    )
}

/**
 * Of a removal, by the state before it: the [person] it takes something from, their [devices]
 * it concerns, and the collections that side stops reading and may keep a copy of
 * ([NativeRemovalPreview.mayKeep]; of a `deviceCut`, an upper bound).
 */
private class RemovedSide(
    val person: Id,
    val devices: List<Id>,
    val mayKeep: List<Id>,
) {
    companion object {
        fun of(
            state: AccountState,
            target: RemovalTarget,
        ): RemovedSide {
            val devicesOf = { person: Id -> state.countingOf<DeviceAdd>().filter { it.by == person }.map { it.id } }
            val readBy = { person: Id ->
                state.access.keys.filter { it.person == person }.map { it.collection }.distinct().sorted()
            }
            return when (target) {
                is RemovalTarget.Revoke -> {
                    val grant = state.counting.getValue(target.grant) as Grant
                    val other = state.countingOf<Grant>().any {
                        it.person == grant.person && it.collection == grant.collection &&
                            it.id != grant.id && it.id !in state.revoked
                    }
                    val mayKeep = listOf(grant.collection).filter { !other && it in state.collections }
                    RemovedSide(grant.person, devicesOf(grant.person), mayKeep)
                }

                is RemovalTarget.PersonRemove ->
                    RemovedSide(target.person, devicesOf(target.person), readBy(target.person))

                // What the person reads: the device may never have been handed some of it.
                is RemovalTarget.DeviceCut -> {
                    val person = (state.counting.getValue(target.device) as DeviceAdd).by
                    RemovedSide(person, listOf(target.device), readBy(person))
                }
            }
        }
    }
}

/** The entries of [chain], one chain's rows, inside a cut-off that names [named]: those and what they lead back to. */
private fun inside(
    named: List<Id>,
    chain: List<NativeEntry>,
): List<NativeEntry> {
    val byId = chain.associateBy { Id.of(it.entryId) }
    val seen = LinkedHashMap<Id, NativeEntry>()
    val next = ArrayDeque(named)
    while (next.isNotEmpty()) {
        val id = next.removeFirst()
        val row = byId[id]?.takeIf { id !in seen } ?: continue
        seen[id] = row
        row.prev?.let { next.addLast(Id.of(it)) }
    }
    return seen.values.toList()
}
