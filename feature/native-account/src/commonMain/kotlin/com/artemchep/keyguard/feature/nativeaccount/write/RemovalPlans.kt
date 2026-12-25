package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.CutPageFields
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceCutFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KeysFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KindFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonRemoveFields
import com.artemchep.keyguard.feature.nativeaccount.codec.RevokeFields
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.CutReference
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

// The three removals that carry cut-offs, as the host's device
// plans them from its state (the model's `gen.Sim.keyparts`, `cuts` and `person_remove`), and
// what it leaves out where one would not fit a mailbox item.

/** What a removal of the host removes. */
sealed interface RemovalTarget {
    /** A `revoke` of [grant]. */
    data class Revoke(val grant: Id) : RemovalTarget

    /** A `personRemove` of [person]. */
    data class PersonRemove(val person: Id) : RemovalTarget

    /** A `deviceCut` of [device]. */
    data class DeviceCut(val device: Id) : RemovalTarget
}

/**
 * What a removal leaves out to fit [REMOVAL_LIMIT]. The writer
 * can defer key material to `rekey` statements and omit redundant ancestor hints. It sends
 * chain ends and the devices in `last` in separate pages if necessary.
 *
 * @property keyboxes the people other than the host who are not sealed every new key the whole
 * removal would seal them, for their keyboxes or the declarations were left out: each then
 * gets them in a `rekey` the host signs.
 * @property declarations of a `personRemove`, the collections whose new key is left to a
 * `rekey`, which declares it with the host's keybox; their old keys are closed all the same.
 * @property cutOffs what the cut-offs leave out of the default.
 * @property devices devices omitted from `last`. Always empty in plans the writer produces.
 */
data class LeftOut(
    val keyboxes: List<Id>,
    val declarations: List<Id>,
    val cutOffs: CutOffsLeftOut,
    val devices: List<Id> = emptyList(),
) {
    val isEmpty: Boolean
        get() = keyboxes.isEmpty() && declarations.isEmpty() && cutOffs.isEmpty && devices.isEmpty()
}

/**
 * A removal of the host, as planned from the signing device's state, with no secret in it:
 * what the app shows before the host enters the app password, and what the writer signs from
 * the state it is handed then.
 *
 * @property last of a `personRemove`, the removed person's `deviceAdd` statements that count on
 * the device and that it names, sorted; empty for the other kinds.
 * @property cuts one cut-off per chain, by [CHAIN_ORDER].
 * @property keys the new keys and their keyboxes; none for a `deviceCut`.
 * @property leftOut what was left out for size; nothing where it fits whole.
 * @property emptyChains the chains the removal covers that the device holds and in which it
 * names nothing, for no entry of them is signed, allowed and whole there: the statement lists
 * no cut-off for them, so nothing of them is inside once it counts. By [CHAIN_ORDER].
 * @property prev the ids that fit in the statement's `prev` for an unpaged removal. Empty for
 * a paged removal, whose statement names the last page once the writer has signed it.
 * @property size the statement's bytes, `prev` and its signature included, at most [REMOVAL_LIMIT].
 */
data class RemovalPlan(
    val target: RemovalTarget,
    val last: List<Id>,
    val cuts: List<CutOffPlan>,
    val keys: KeysPlan,
    val leftOut: LeftOut,
    val emptyChains: List<ChainId>,
    val prev: List<Id>,
    val size: Int,
    val pages: List<CutPageFields> = emptyList(),
) {
    internal fun fields(
        keys: KeysFields,
        tail: Id? = null,
    ): KindFields {
        val reference = pages.lastOrNull()?.let { CutReference(tail ?: it.target, pages.size.toULong()) }
        val cutOffs = if (reference == null) cuts.map { it.toFields() } else emptyList()
        return when (target) {
            is RemovalTarget.Revoke -> RevokeFields(target.grant, cutOffs, keys, reference)

            is RemovalTarget.PersonRemove -> PersonRemoveFields(
                target.person,
                if (reference == null) last else emptyList(),
                cutOffs,
                keys,
                reference,
            )

            is RemovalTarget.DeviceCut -> DeviceCutFields(target.device, cutOffs, reference)
        }
    }
}

/**
 * Everything a removal would carry with nothing left out, by the signing device's state.
 *
 * @property fresh the collections it makes a new key for, sorted.
 * @property readers each person other than the host with access once it counts, to the
 * collections of [fresh] they read then.
 * @property empty the covered chains the device holds with nothing to name.
 */
internal class RemovalDraft(
    val target: RemovalTarget,
    val statements: StatementsHeld,
    val last: List<Id>,
    val cuts: List<ChainCut>,
    val fresh: List<Id>,
    val readers: Map<Id, List<Id>>,
    val empty: List<ChainId> = emptyList(),
)

/**
 * What a removal leaves out: [otherKeyboxes], the keyboxes of everyone but the host (the
 * model's `defer`), and the new keys of [declarations] (its `overflow`). [cutLevel] limits
 * the distance of the redundant ancestors named with each chain end.
 */
internal data class Leaving(
    val otherKeyboxes: Boolean,
    val declarations: Set<Id>,
    val cutLevel: CutLevel,
) {
    companion object {
        val Nothing = Leaving(otherKeyboxes = false, declarations = emptySet(), cutLevel = CutLevel.Default)
    }
}

/**
 * A `revoke` of [grant]: a cut-off for every chain under it that
 * the device holds; a new key for its collection, also where the person keeps another grant,
 * sealed to the host and to everyone with access once it counts.
 */
internal fun revokeDraft(
    statements: StatementsHeld,
    questions: GiveQuestions,
    grant: Grant,
): RemovalDraft {
    val state = statements.state
    val after = stateWith(statements) { Revoke(it, grant.id, emptyMap(), KeysPart.Empty) }
    val cuts = defaultCutOffs(questions, statements.asHoldings, state) { it.auth == grant.id }
    return RemovalDraft(
        target = RemovalTarget.Revoke(grant.id),
        statements = statements,
        last = emptyList(),
        cuts = cuts.cuts,
        fresh = listOf(grant.collection),
        readers = readersAfter(statements, after, listOf(grant.collection)),
        empty = cuts.empty,
    )
}

/**
 * A `personRemove` of [person]: `last`, the person's `deviceAdd`
 * statements that count on the device; a cut-off for every chain of every device of theirs; a
 * new key for every collection that exists by the device's state, sealed to the host and to
 * each remaining person with the keys of what they read. A person removed already is removed
 * again the same way: `last` is then what the earlier removals let
 * count, and every key is renewed again.
 */
internal fun personRemoveDraft(
    statements: StatementsHeld,
    questions: GiveQuestions,
    person: Id,
): RemovalDraft {
    val state = statements.state
    val last = state.countingOf<DeviceAdd>().filter { it.by == person }.map { it.id }.sorted()
    val fresh = state.collections.sorted()
    val after = stateWith(statements) { PersonRemove(it, person, last.toSet(), emptyMap(), KeysPart.Empty) }
    val cuts = defaultCutOffs(questions, statements.asHoldings, state) { chain ->
        (state.counting[chain.device] as? DeviceAdd)?.by == person
    }
    return RemovalDraft(
        target = RemovalTarget.PersonRemove(person),
        statements = statements,
        last = last,
        cuts = cuts.cuts,
        fresh = fresh,
        readers = readersAfter(statements, after, fresh),
        empty = cuts.empty,
    )
}

/** A `deviceCut` of [device]: a cut-off for every chain of it, and no key. */
internal fun deviceCutDraft(
    statements: StatementsHeld,
    questions: GiveQuestions,
    device: Id,
): RemovalDraft {
    val state = statements.state
    val cuts = defaultCutOffs(questions, statements.asHoldings, state) { it.device == device }
    return RemovalDraft(
        target = RemovalTarget.DeviceCut(device),
        statements = statements,
        last = emptyList(),
        cuts = cuts.cuts,
        fresh = emptyList(),
        readers = emptyMap(),
        empty = cuts.empty,
    )
}

private fun readersAfter(
    statements: StatementsHeld,
    after: AccountState,
    fresh: List<Id>,
): Map<Id, List<Id>> = after.access.keys
    .filter { it.collection in fresh && it.person != statements.account.host }
    .groupBy({ it.person }, { it.collection })
    .mapValues { (_, collections) -> collections.sorted() }

/**
 * The plan of this draft when it leaves out what [leaving] says, with no id in `prev`; [size]
 * is its statement's bytes then. Its `prev` is the signing's to add ([RemovalPlan.prev]).
 */
internal fun RemovalDraft.plan(
    leaving: Leaving,
    size: (RemovalPlan) -> Int,
): RemovalPlan {
    val host = statements.account.host
    val declared = fresh.filter { it !in leaving.declarations }
    val boxes = mutableMapOf<Id, List<PlannedKey>>()
    if (declared.isNotEmpty()) boxes[host] = declared.map(PlannedKey::New)
    if (!leaving.otherKeyboxes) {
        for ((person, collections) in readers) {
            val keys = collections.filter { it in declared }.map(PlannedKey::New)
            if (keys.isNotEmpty()) boxes[person] = keys
        }
    }
    val leftBoxes = readers.filter { (person, collections) -> boxes[person].orEmpty().size < collections.size }.keys
    val (cutOffs, cutsLeftOut) = cutOffsAt(cuts, leaving.cutLevel)
    val unsized = RemovalPlan(
        target = target,
        last = last,
        cuts = cutOffs,
        keys = keysPlan(statements, declared, boxes),
        leftOut = LeftOut(
            keyboxes = leftBoxes.sorted(),
            declarations = fresh.filter { it in leaving.declarations },
            cutOffs = cutsLeftOut,
        ),
        emptyChains = empty,
        prev = emptyList(),
        size = 0,
    )
    return unsized.copy(size = size(unsized))
}

/** Defer key material, then omit ancestor hints. Page the full evidence if still too large. */
@Suppress("ReturnCount") // It fits whole; or at one of the steps; or nothing fits.
internal fun RemovalDraft.fit(
    limit: Int,
    size: (RemovalPlan) -> Int,
): RemovalPlan? {
    val fits = { plan: RemovalPlan -> plan.size <= limit }
    val whole = plan(Leaving.Nothing, size)
    if (fits(whole)) return whole

    // The keyboxes of other readers go first.
    fun withoutOtherBoxes(
        kept: Int,
        level: CutLevel = CutLevel.Default,
    ) = plan(
        Leaving(otherKeyboxes = true, declarations = fresh.drop(kept).toSet(), cutLevel = level),
        size,
    )
    val hostOnly = withoutOtherBoxes(fresh.size)
    if (fits(hostOnly)) return hostOnly

    // Keep the cut-offs whole with as many declarations as fit.
    val fewest = if (target is RemovalTarget.PersonRemove) 0 else fresh.size
    if (fresh.size > fewest && fits(withoutOtherBoxes(fewest))) {
        val kept = largestFitting(fresh.size) { fits(withoutOtherBoxes(it)) }
        return withoutOtherBoxes(kept)
    }

    // Level zero keeps every end. If even that is too large, move the evidence to pages.
    val levels = CutLevel.all
    val level = largestFitting(levels.lastIndex) { fits(withoutOtherBoxes(fewest, levels[it])) }
    val reduced = withoutOtherBoxes(fewest, levels[level])
    if (fits(reduced)) return reduced
    val pages = reduced.cutPages()
    if (pages.isEmpty()) return null
    val paged = reduced.copy(pages = pages)
    return paged.copy(size = size(paged)).takeIf(fits)
}
