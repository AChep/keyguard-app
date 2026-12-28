package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** The most rooms a device keeps in one account. */
const val ROOMS_LIMIT: Int = 16

/**
 * A room kept this long is given up for a candidate that waits, and a candidate whose room was
 * given up waits this long before it takes another (an hour).
 */
const val TURN_MILLIS: Long = 60L * 60 * 1000

/** Two rooms on each side of the device in each collection's ring. */
private const val READERS_PER_SIDE = 2

/** A device not met for this long comes last (30 days). */
const val NOT_MET_MILLIS: Long = 30L * 24 * 60 * 60 * 1000

/**
 * The peers a device keeps a room with, in order, at most [ROOMS_LIMIT]: the first
 * [ROOMS_LIMIT] of [roomCandidates], the order before turns. A link takes its rooms of the
 * candidates by turns ([roomTurn]).
 */
fun rooms(
    giverState: GiverState,
    lastMet: (Id) -> Long?,
    now: Long,
): List<Id> = roomCandidates(giverState, lastMet, now).devices.take(ROOMS_LIMIT)

/**
 * Every device that would get a room if there were no limit of rooms ([devices], in order), each
 * one's person ([persons]), and, on a guest's device, the host's device it met most recently
 * ([anchor]): the one that holds the host's place, given up only to another device of the host
 * once it has had no session for an hour.
 */
class RoomCandidates(
    val devices: List<Id>,
    val persons: Map<Id, Id>,
    val anchor: Id?,
    /** Computed from the full roster, so filtering a peer locally cannot shift other pairs. */
    internal val peerAtHour: ((Long) -> Id)? = null,
) {
    /** These candidates, only those [keep] answers `true` for. */
    fun filter(keep: (Id) -> Boolean): RoomCandidates = RoomCandidates(
        devices = devices.filter(keep),
        persons = persons.filterKeys(keep),
        anchor = anchor?.takeIf(keep),
        peerAtHour = peerAtHour,
    )

    override fun toString(): String = "RoomCandidates(${devices.size})"
}

/**
 * The peers a device may keep a room with, in order.
 * A session needs both devices in the room, so the rule is one both sides of a pair come to
 * from the same statements:
 *
 * 1. its person's own active devices;
 * 2. on a guest's device, every active device of the host; on a host's device, every active
 *    device of every guest; each the most recently met first;
 * 3. for each collection it reads, in the ring of the active devices of that collection's
 *    readers ordered by id, the two after its own and the two before it, counted round.
 *
 * The order is that of the limit of [ROOMS_LIMIT] ([rooms] is its first [ROOMS_LIMIT]): the
 * person's own active devices, in every place of the first [ROOMS_LIMIT] but one where, on a
 * guest's device, the host has an active device; then that one, the host's device met most
 * recently, met in 30 days or not, so that the device still hears what only the host signs;
 * then the own devices past those places; then the rest in the order above, a device not met for
 * [NOT_MET_MILLIS] by [now] last. Among the own devices too, one not met for that long comes
 * after the others. No statement is refused for the app's limit of devices a person has, so a
 * guest with more own devices than rooms still keeps the host's. [lastMet] is when the app
 * last met each device, null where never. Only devices active by the device's state: a device
 * that is not active has no candidate. In a private account these are the person's own active
 * devices.
 *
 * Each step is the same seen from either side: so where two devices hold the same statements
 * and neither is past its limit, each keeps the room of the other. Above the limit [roomTurn]
 * coordinates one place by UTC hour. Devices with different statements can still choose
 * differently until they hold the same roster.
 */
fun roomCandidates(
    giverState: GiverState,
    lastMet: (Id) -> Long?,
    now: Long,
): RoomCandidates {
    val statements = giverState.statements
    val state = giverState.state
    val me = statements.device?.takeIf(state::isActive) ?: return RoomCandidates(emptyList(), emptyMap(), null)
    val roster = state.devices.filterValues { it.active }.keys.sorted()
    val active = roster.filter { it != me }
    val person = statements.person
    val recent = { device: Id -> lastMet(device)?.let { now - it <= NOT_MET_MILLIS } == true }
    val personOf = { device: Id -> state.devices.getValue(device).person }
    val own = active.filter { personOf(it) == person }
    val host = statements.account.host
    val byMet = compareByDescending<Id> { lastMet(it) ?: Long.MIN_VALUE }.thenBy { it }
    val others = active
        .filter { device -> if (person == host) personOf(device) != host else personOf(device) == host }
        .sortedWith(byMet)
    val readers = state.access.keys
        .filter { it.person == person }
        .map { it.collection }
        .sorted()
        .flatMap { collection -> ringNeighbours(state, active, me, collection) }
    val (ownMet, ownNotMet) = own.partition(recent)
    val hostDevice = others.firstOrNull().takeIf { person != host }
    val rest = (others + readers).distinct().filter { it !in own && it != hostDevice }
    val (met, notMet) = rest.partition(recent)
    val ownPlaces = if (hostDevice == null) ROOMS_LIMIT else ROOMS_LIMIT - 1
    val owns = ownMet + ownNotMet
    val devices = owns.take(ownPlaces) + listOfNotNull(hostDevice) + owns.drop(ownPlaces) + met + notMet
    return RoomCandidates(
        devices = devices,
        persons = devices.associateWith(personOf),
        anchor = hostDevice,
        // Every guest already keeps a sole host device in its protected place.
        peerAtHour = if (person == host && own.isEmpty()) null else pairedByHour(roster, me),
    )
}

/**
 * Ranks i and j meet when i + j equals the UTC hour modulo the cycle length. Pad the
 * roster to a length coprime to 24 so every pair's turn visits every hour of the day.
 * Empty places count as self matches and leave the usual local turns unchanged.
 */
private fun pairedByHour(
    roster: List<Id>,
    me: Id,
): (Long) -> Id {
    val rank = roster.binarySearch(me)
    // Two and three are the only prime factors of 24.
    val cycle = generateSequence(roster.size) { it + 1 }.first { it % 2 != 0 && it % 3 != 0 }
    return { hour -> roster.getOrNull((hour - rank).mod(cycle)) ?: me }
}

/**
 * In the ring of the active reader devices of [collection] ordered by id, [me] among them, the
 * two after [me] and the two before it, counted round: the nearest first, after before before.
 */
private fun ringNeighbours(
    state: AccountState,
    active: List<Id>,
    me: Id,
    collection: Id,
): List<Id> {
    val readers = active.filter { device ->
        val level: AccessLevel? = state.accessOf(state.devices.getValue(device).person, collection)
        level != null
    }
    val after = readers.filter { it > me } + readers.filter { it < me }
    val before = after.reversed()
    return (1..READERS_PER_SIDE)
        .flatMap { step -> listOfNotNull(after.getOrNull(step - 1), before.getOrNull(step - 1)) }
        .distinct()
}
