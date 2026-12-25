package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * Independent reference for `PeerView.mayHand` and `mailboxReceivers`. Update this rule only when
 * the delivery contract changes.
 *
 * Only removals go to inactive devices. A `deviceRemove` must name the device and be signed by its
 * person, unless the giver cannot identify that person.
 *
 * The reference reads only the held statements and [AccountState].
 */
internal object FrozenHanding {
    /** A person's device after the first is left items only if met this recently: 3 days. */
    private const val LATER_DEVICE_MET_MILLIS: Long = 3L * 24 * 60 * 60 * 1000

    /** The active devices of one person that a giver leaves items for. */
    private const val DEVICES_PER_PERSON: Int = 2

    /**
     * The giver of [statements] may hand [statement] to [peer]: any statement to an active
     * device, see [isActive]; to one that is not, what [mayHandNotActive] says.
     */
    fun mayHand(
        statements: StatementsHeld,
        peer: Id,
        recordedPerson: Id?,
        statement: Statement,
    ): Boolean = isActive(statements, peer) || mayHandNotActive(statements, peer, recordedPerson, statement)

    /** [peer] is an active device by the giver's state, and not the giver itself. */
    fun isActive(
        statements: StatementsHeld,
        peer: Id,
    ): Boolean = activeOf(statements)(peer)

    /** [isActive] of each peer, by one state worked out from [statements]. */
    fun activeOf(statements: StatementsHeld): (Id) -> Boolean {
        val state = AccountState.of(statements.asHoldings)
        return { peer -> state.isActive(peer) && peer != statements.device }
    }

    /**
     * The person of [peer]: the signer of the `deviceAdd` of its id the giver holds, counting or
     * kept beside a header; a statement of another kind under that id gives none. Else
     * [recordedPerson], the person the app recorded for it.
     */
    fun personOf(
        statements: StatementsHeld,
        peer: Id,
        recordedPerson: Id?,
    ): Id? = ((statements.statements[peer] ?: statements.keptBeside[peer]) as? DeviceAdd)?.by ?: recordedPerson

    /**
     * What a device that is not active may be handed: the `deviceCut` that names it, the
     * `deviceRemove` that names it signed by its person ([personOf]) or of a device whose person
     * the giver cannot tell, or the `personRemove` that names its person.
     */
    fun mayHandNotActive(
        statements: StatementsHeld,
        peer: Id,
        recordedPerson: Id?,
        statement: Statement,
    ): Boolean = when (statement) {
        is DeviceRemove ->
            statement.device == peer &&
                personOf(statements, peer, recordedPerson).let { it == null || it == statement.by }

        is DeviceCut -> statement.device == peer

        is PersonRemove -> personOf(statements, peer, recordedPerson)?.let { it == statement.person } == true

        else -> false
    }

    /**
     * The devices that are not active that the giver leaves mailbox items for: each whose
     * `deviceAdd` it holds, counting or kept beside a header, that is not active and is not the
     * giver. By id.
     */
    fun notActiveReceivers(statements: StatementsHeld): List<Id> {
        val state = AccountState.of(statements.asHoldings)
        return (statements.statements.values + statements.keptBeside.values)
            .filterIsInstance<DeviceAdd>()
            .map { it.id }
            .filter { it != statements.device && !state.isActive(it) }
            .distinct()
            .sorted()
    }

    /**
     * The devices that are not active a row of [statement] is written for, as the store's
     * `toLeave` picks them: of [notActiveReceivers], those it may hand [statement] to, by the
     * `deviceAdd` it holds alone (no recorded person). By id.
     */
    fun notActiveReceiversOf(
        statements: StatementsHeld,
        statement: Statement,
    ): List<Id> = notActiveReceivers(statements).filter { mayHandNotActive(statements, it, null, statement) }

    /**
     * Of each person's active devices, the two the giver met most recently by [lastMet] (a tie
     * to the lower id), the second only where met within 3 days of [now]; never the giver. By
     * person, then as chosen.
     */
    fun activeReceivers(
        statements: StatementsHeld,
        lastMet: (Id) -> Long?,
        now: Long,
    ): List<Id> {
        val state = AccountState.of(statements.asHoldings)
        val recent = compareByDescending<Id> { lastMet(it) ?: Long.MIN_VALUE }.thenBy { it }
        return state.devices
            .filter { (device, standing) -> standing.active && device != statements.device }
            .entries
            .groupBy({ it.value.person }, { it.key })
            .entries
            .sortedBy { it.key }
            .flatMap { (_, devices) ->
                val ranked = devices.sortedWith(recent).take(DEVICES_PER_PERSON)
                ranked.take(1) + ranked.drop(1).filter { device ->
                    lastMet(device)?.let { now - it <= LATER_DEVICE_MET_MILLIS } == true
                }
            }
    }
}
