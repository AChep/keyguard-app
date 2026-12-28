package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.account.RemovalLists
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement

/**
 * How an entry was offered: by whom, and how.
 *
 * @property holders the giver the history named, or every device that held the entry.
 * @property routed only holders that may give it by their own state (`Run.may_give`).
 * @property inItem it came in a mailbox item, whose removals the item named ([BundleJudge] and
 * [MailboxStateJudge] judge them).
 */
data class OfferedBy(
    val holders: List<ReplayedDevice>,
    val routed: Boolean,
    val inItem: Boolean,
)

/** An answer to an entry offer that the giver side gives before the device's rule runs. */
data class GiverAnswer(
    val answer: String,
    val why: String,
)

/**
 * Which of an entry's holders may give it to a device, worked out the model's way, as
 * `check.Run.step` decides before the device's own rule runs (`replay.py`, `ev_offer`). The
 * answer the replay compares is the module's, by `give` ([GivingJudge.entry]); this one must
 * agree with it, and is the answer only where `give` cannot judge: a modified app's device, which
 * takes from anyone, and a device not enrolled. Its answers are counted apart.
 *
 * @param world every object of the trace, as one holder: the model's giver side reads the
 * world.
 */
class GiverSide(private val world: Holdings) {
    /**
     * The answer to an offer of [entry] to [receiver] when no holder may give it; null when
     * one may, and the device's rule decides.
     */
    fun answerBeforeTheRule(
        receiver: ReplayedDevice,
        entry: EntryHeader,
        offer: OfferedBy,
    ): GiverAnswer? {
        val holders = holdersThatMayGive(receiver, entry, offer)
        val fromOwnDevices = if (privatePartOf(entry) != null && !receiver.modified) {
            // A private part only from an active device of the receiver's own
            // person, by the receiver's state.
            val own = receiver.answers.state
            holders.filter { own.isActiveDeviceOf(it.holdings.device, receiver.holdings.person) }
        } else {
            holders
        }
        val givers = if (offer.inItem) {
            fromOwnDevices
        } else {
            fromOwnDevices.filter { holdsGiversRemovals(receiver, it, entry) }
        }
        return when {
            givers.isNotEmpty() -> null

            holders.isNotEmpty() && fromOwnDevices.isEmpty() ->
                GiverAnswer("notown", "offer e: notown, by AccountState.isActiveDeviceOf")

            fromOwnDevices.isNotEmpty() ->
                GiverAnswer("wait", "offer e: wait for the giver's removals (harness)")

            else -> GiverAnswer("none", "offer e: no holder may give it (harness)")
        }
    }

    /** The holders that may give [entry] to [receiver] by their own state, where the history asks so. */
    private fun holdersThatMayGive(
        receiver: ReplayedDevice,
        entry: EntryHeader,
        offer: OfferedBy,
    ): List<ReplayedDevice> {
        val routed = if (offer.routed && !offer.inItem) {
            offer.holders.filter { entry.id in it.holdings.headers && mayGive(it, receiver, entry) }
        } else {
            offer.holders
        }
        return if (privatePartOf(entry) != null && !offer.inItem) {
            routed.filter { it.modified || mayGive(it, receiver, entry) }
        } else {
            routed
        }
    }

    /** The person whose private part [entry] is of, or null (`check.Run.part`). */
    private fun privatePartOf(entry: EntryHeader): Id? = world.privatePartOf(world.collectionOf(entry))

    /**
     * As in `check.Run.may_give`, by the giver's state, the receiver
     * is active and may read the entry's collection; a private part only an active device of
     * its person.
     */
    private fun mayGive(
        giver: ReplayedDevice,
        receiver: ReplayedDevice,
        entry: EntryHeader,
    ): Boolean {
        val state = giver.answers.state
        val part = privatePartOf(entry)
        return if (part != null) {
            state.isActiveDeviceOf(receiver.holdings.device, part)
        } else {
            state.isActive(receiver.holdings.device) &&
                state.accessOf(receiver.holdings.person, world.collectionOf(entry)) != null
        }
    }

    /**
     * As in `check.Run.f2`, the receiver holds every removal that
     * shuts someone out that the giver holds, of the host and of the person whose device wrote
     * the entry, or holds it void.
     */
    private fun holdsGiversRemovals(
        receiver: ReplayedDevice,
        giver: ReplayedDevice,
        entry: EntryHeader,
    ): Boolean {
        val host = world.host
        // The writer, as the giver tells it from a `deviceAdd` it holds.
        val writer = giver.holdings.statement(entry.device)?.by
        val held = receiver.holdings
        val lists = RemovalLists(held.statements.values, host)
        return giver.holdings.statements.values
            .filter { (it.by == host || it.by == writer) && shutsSomeoneOut(it) }
            .filter { it.id !in held.statements && it.id !in held.foundVoid }
            .all { it.by != host && lists.voids(it) }
    }

    private fun shutsSomeoneOut(statement: Statement): Boolean =
        statement is PersonRemove || statement is DeviceRemove || statement is DeviceCut || statement is Revoke
}
