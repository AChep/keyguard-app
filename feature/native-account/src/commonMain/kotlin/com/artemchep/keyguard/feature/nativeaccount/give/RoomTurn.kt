package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.model.Id

/**
 * The rooms a device keeps now, in the candidates' order, and when to look again ([lookAt], in
 * milliseconds; null where nothing changes with time alone).
 */
class RoomTurn(
    val rooms: List<Id>,
    val lookAt: Long?,
)

/**
 * Which of [candidates] keep a room now, at most [limit]: so that a device past the limit still
 * gets a room in turn, and hears of a removal from more than the mailbox. [kept] is the rooms the
 * device keeps now and since when, [lastRoom] when each candidate that waits last had a room (none
 * where it never had one, as after a restart), [quiet] the rooms of [kept] with no session open
 * now and since when none is (the room's start, or the end of its last session; a room missing has
 * a session open), and [now] the time; all in milliseconds. The app's choice of delivery: nothing
 * of what counts depends on it.
 *
 * - **Where the candidates fit the limit,** all of them, and no time to look again.
 * - **One shared turn.** Reserve the pair for this UTC hour before filling the other rooms.
 *   This place may interrupt a local turn or its cooldown. It never displaces the host's
 *   protected place or gives the host a second room at the cost of someone's only room.
 * - **A place for each person first.** On a guest's device the host keeps a place: its device
 *   met most recently ([RoomCandidates.anchor]) holds it; for the hour after the anchor gave it
 *   up, the host's device that took it. Then each person that keeps a room keeps one, the first
 *   of theirs in the candidates' order; then each person with none gets a place for their first
 *   device; then the other rooms kept stay; then a place still free goes as a turn would give it
 *   (below): to one that waited longest, one whose room ended less than [TURN_MILLIS] ago only
 *   where nobody else waits. So with no more persons than places every person keeps a room at
 *   every moment. A room kept that finds no place ends now.
 * - **Giving up a room.** While a candidate waits, a room kept for [TURN_MILLIS] is given up
 *   for it. A room of a person with more than one room gives way first, the one kept longest, of
 *   two the later in the candidates' order; only where none of those may give way now does a
 *   person's only room, the one kept longest. The candidate that gets it is one whose person has
 *   no room first; then, among each, the one that waited longest: one that never had a room,
 *   then the one whose last room ended longest ago, the candidates' order settling a tie. One
 *   whose room ended less than [TURN_MILLIS] ago takes none, so that a room given up is not taken
 *   back at once. All turns due now are taken in order, reconsidering who may give way and
 *   who may take a room after each turn.
 * - **The host's place** gives way only where no other room may, only to another device of the
 *   host that waits, and only once kept for [TURN_MILLIS] with no session open in it for as long:
 *   a host's device that is there keeps it, one gone for good gives it up.
 * - **What is never given up:** a person's only room to a device of another person that has a
 *   room. It goes to a device of the same person, or of a person with none: so a device serves
 *   every person in turn, also with more persons than places.
 *
 * It is deterministic, and never answers more rooms than [limit]. The time to look again is the
 * next shared turn, local swap or return of the anchor, whichever comes first.
 * A time an hour past the last a `Long` names never comes.
 */
@Suppress("LongParameterList") // The candidates, the limit, the history of the rooms, and the time.
fun roomTurn(
    candidates: RoomCandidates,
    limit: Int,
    kept: Map<Id, Long>,
    lastRoom: Map<Id, Long>,
    now: Long,
    quiet: Map<Id, Long> = emptyMap(),
): RoomTurn {
    val order = candidates.devices
    if (order.size <= limit || limit <= 0) return RoomTurn(order.take(limit.coerceAtLeast(0)), null)
    // A device with no person known is a person of its own.
    val personOf = { device: Id -> candidates.persons[device] ?: device }
    val anchor = candidates.anchor?.takeIf { it in order }
    val shared = candidates.sharedTurn(limit, now)
    val turns = Turns(order, anchor, personOf, kept, lastRoom, quiet, now, shared?.partner)
    val held = order.filter { it in kept }
    val chosen = LinkedHashSet<Id>()
    val persons = HashSet<Id>()
    val place = { device: Id ->
        if (chosen.size < limit && chosen.add(device)) persons += personOf(device)
    }
    turns.seat?.let(place)
    shared?.partner?.let(place)
    held.forEach { if (personOf(it) !in persons) place(it) }
    order.forEach { if (personOf(it) !in persons) place(it) }
    held.forEach(place)
    turns.takers(chosen).forEach(place)
    turns.ended(held.filter { it !in chosen })

    val local = turns.takeTurns(chosen)
    return RoomTurn(
        rooms = order.filter { it in chosen },
        lookAt = listOfNotNull(local, shared?.until).minOrNull(),
    )
}

private class SharedTurn(
    val partner: Id?,
    val until: Long?,
)

/** Keep the usual host seat and one place per person ahead of a second host room. */
private fun RoomCandidates.sharedTurn(
    limit: Int,
    now: Long,
): SharedTurn? {
    val paired = peerAtHour
    val host = anchor?.let(persons::get)
    val spare = host == null || limit > persons.values.toSet().size
    // If all non-host devices fit beside the host's one protected place, only its quiet
    // hour can change a room. No need to wake at a UTC boundary.
    val canRotate = spare || (limit > 1 && devices.count { persons[it] != host } >= limit)
    if (paired == null || !canRotate) return null
    val partner = paired(now.floorDiv(TURN_MILLIS))
        .takeIf { it in devices && (spare || persons[it] != host) }
    val left = TURN_MILLIS - now.mod(TURN_MILLIS)
    return SharedTurn(partner, if (now > Long.MAX_VALUE - left) null else now + left)
}

/** [time] and [TURN_MILLIS]; null where that is past the last moment a `Long` names. */
private fun afterTurn(time: Long): Long? = if (time > Long.MAX_VALUE - TURN_MILLIS) null else time + TURN_MILLIS

/** The later of [a] and [b]; null where either never comes. */
private fun latest(
    a: Long?,
    b: Long?,
): Long? = if (a == null || b == null) null else maxOf(a, b)

/** The turns of one look: who may give up a room for whom, and when. */
@Suppress("LongParameterList", "TooManyFunctions") // The rule's inputs, as [roomTurn] has them; each part of a turn.
private class Turns(
    val order: List<Id>,
    val anchor: Id?,
    val personOf: (Id) -> Id,
    kept: Map<Id, Long>,
    lastRoom: Map<Id, Long>,
    val quiet: Map<Id, Long>,
    val now: Long,
    val partner: Id?,
) {
    private val rank = order.withIndex().associate { (index, id) -> id to index }

    /** Since when each room is kept: a room taken at this look, since [now]. */
    private val since = HashMap(kept)

    /** When each waiting candidate last had a room. */
    private val ended = HashMap(lastRoom)

    /** The host, on a guest's device. */
    private val host = anchor?.let(personOf)

    /** The device that holds the host's place; null where there is none. */
    var seat: Id? = seatOf { it in kept }
        private set

    /**
     * The anchor, where it holds a room, or may take one now, or no other device of the host
     * holds one; else the first device of the host that does, in the order.
     */
    private fun seatOf(holds: (Id) -> Boolean): Id? = anchor?.let { anchor ->
        if (holds(anchor) || isReady(takerReady(anchor))) {
            anchor
        } else {
            order.firstOrNull { holds(it) && personOf(it) == host } ?: anchor
        }
    }

    private fun isReady(at: Long?): Boolean = at != null && at <= now

    private fun sinceOf(device: Id): Long = since[device] ?: now

    /** When [device] may give up its room; null where never. */
    private fun giverReady(device: Id): Long? = if (device == partner) null else afterTurn(sinceOf(device))

    /** When [device] may take a room: at once where it never had one; null where never. */
    private fun takerReady(device: Id): Long? {
        val end = ended[device] ?: return Long.MIN_VALUE
        return afterTurn(end)
    }

    /**
     * When the room of the host's place, [device], may give way: kept for [TURN_MILLIS], and as
     * long with no session open in it; null while one is open.
     */
    private fun seatReady(device: Id): Long? {
        val quietSince = quiet[device] ?: return null
        return latest(giverReady(device), afterTurn(quietSince))
    }

    /** The rooms of [devices] end now: kept no more, they wait since now. */
    fun ended(devices: List<Id>) {
        devices.forEach { device ->
            since -= device
            ended[device] = now
        }
    }

    /** How many of [rooms] are of [person]. */
    private fun roomsOf(
        rooms: Set<Id>,
        person: Id,
    ): Int = rooms.count { personOf(it) == person }

    /** The waiting candidates: of a person with no room first; then the one that waited longest. */
    fun takers(rooms: Set<Id>): List<Id> = order
        .filter { it !in rooms }
        .sortedWith(
            compareBy<Id> { roomsOf(rooms, personOf(it)) > 0 }
                .thenBy { ended[it] ?: Long.MIN_VALUE }
                .thenBy { rank.getValue(it) },
        )

    /**
     * The rooms that may give way, but the host's place: those of a person with more than one
     * room first, then each person's only room; the one kept longest first, of two the later in
     * the order.
     */
    private fun givers(rooms: Set<Id>): List<Id> = rooms
        .filter { it != seat }
        .sortedWith(
            compareBy<Id> { roomsOf(rooms, personOf(it)) == 1 }
                .thenBy { sinceOf(it) }
                .thenByDescending { rank.getValue(it) },
        )

    /**
     * [giver]'s room may go to [taker]: a person's only room goes only to a device of the same
     * person, or of a person with no room.
     */
    private fun mayGive(
        rooms: Set<Id>,
        taker: Id,
        giver: Id,
    ): Boolean {
        val person = personOf(giver)
        val other = personOf(taker)
        return person == other || roomsOf(rooms, person) > 1 || roomsOf(rooms, other) == 0
    }

    /** The host's place in [rooms], where it may give way now. */
    private fun seatGiving(rooms: Set<Id>): Id? = seat?.takeIf { it in rooms && isReady(seatReady(it)) }

    /**
     * Each swap retires an old room. Both the new room and the device that gave way must
     * wait an hour, so at most the original number of rooms can turn at [now].
     */
    fun takeTurns(rooms: MutableSet<Id>): Long? {
        while (true) {
            val (taker, giver) = nextSwap(rooms) ?: return next(rooms)
            rooms -= giver
            rooms += taker
            since -= giver
            since[taker] = now
            ended[giver] = now
            ended -= taker
            // While the anchor waits, a newly admitted host device may rank ahead of the
            // current seat. Unless that seat gave way, protect it until another turn is due.
            val nextSeat = seatOf { it in rooms }
            if (giver != seat && nextSeat != seat) {
                val at = next(rooms)
                if (at != now) return at
            }
            seat = nextSeat
        }
    }

    /** The next taker and giver, using the host's place only as a last resort. */
    private fun nextSwap(rooms: Set<Id>): Pair<Id, Id>? {
        val givers = givers(rooms).filter { isReady(giverReady(it)) }
        val hostSeat = seatGiving(rooms)
        if (givers.isEmpty() && hostSeat == null) return null
        val takers = takers(rooms).filter { isReady(takerReady(it)) }
        return takers
            .firstNotNullOfOrNull { taker -> givers.firstOrNull { mayGive(rooms, taker, it) }?.let { taker to it } }
            ?: hostSeat?.let { seat -> takers.firstOrNull { personOf(it) == host }?.let { it to seat } }
    }

    /** The first moment a room of [rooms] may give way; null where none ever does by time alone. */
    private fun next(rooms: Set<Id>): Long? {
        val givers = givers(rooms)
        val takers = takers(rooms)
        val turns = takers.flatMap { taker ->
            givers
                .filter { mayGive(rooms, taker, it) }
                .mapNotNull { giver -> latest(takerReady(taker), giverReady(giver)) }
        }
        val seatTurns = seat?.takeIf { it in rooms }
            ?.let { seat ->
                takers.filter { personOf(it) == host }.mapNotNull { latest(takerReady(it), seatReady(seat)) }
            }
            .orEmpty()
        // The anchor takes its place back once it may take a room.
        val back = anchor?.takeIf { it != seat && it !in rooms }?.let(::takerReady)
        return (turns + seatTurns + listOfNotNull(back)).minOrNull()?.let { maxOf(it, now) }
    }
}
