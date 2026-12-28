package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The collection a change belongs to; each has a shape of its own. */
internal enum class NativeVaultCollection {
    FIRST,
    SECOND,
}

/**
 * Who syncs on the [NativeVaultStage], and how. The members are the devices of a private vault, or
 * the people of a shared one, by index.
 */
internal class NativeVaultPlan(
    /** The member who is offline for a while when there is no relay storage. */
    val far: Int,
    val links: List<Link>,
    /** Where the changes start. */
    val changes: List<Change>,
    /** How long a change travels along a link, in seconds. */
    val travel: Float,
    /** How long a change rests before it goes on, in seconds. */
    val rest: Float,
    /** The least time between two changes on the same link, in seconds. */
    val gap: Float,
    /** All members, in the order in which they come online when there is relay storage. */
    val order: List<Int>,
    /** What the members leave at the relay on their turns. */
    val posts: List<Post>,
) {
    /** A direct link. A change that came along it goes on along the link [next]. */
    class Link(
        val from: Int,
        val to: Int,
        val next: Int,
    )

    class Change(
        val collection: NativeVaultCollection,
        val link: Int,
        val progress: Float = 0f,
        val rest: Float = 0f,
    )

    class Post(
        val from: Int,
        val collection: NativeVaultCollection,
        val recipients: Set<Int>,
    )

    companion object {
        /** Three devices of one person in a loop: every change goes to all of them. */
        val Private = NativeVaultPlan(
            far = 1,
            links = List(3) { Link(from = it, to = (it + 1) % 3, next = (it + 1) % 3) },
            changes = List(6) {
                Change(NativeVaultCollection.FIRST, link = it / 2, progress = if (it % 2 == 0) 0.15f else 0.65f)
            },
            travel = 3.2f,
            rest = 0f,
            gap = 0.8f,
            order = listOf(0, 1, 2),
            posts = List(3) { Post(from = it, NativeVaultCollection.FIRST, setOf(0, 1, 2) - it) },
        )

        /**
         * You, an editor, and two viewers. The editor has both collections and sends changes too;
         * a viewer has one of them.
         */
        val Shared = NativeVaultPlan(
            far = 2,
            links = listOf(
                Link(from = 0, to = 1, next = 0),
                Link(from = 1, to = 0, next = 1),
                Link(from = 0, to = 2, next = 2),
                Link(from = 0, to = 3, next = 3),
            ),
            changes = listOf(
                Change(NativeVaultCollection.FIRST, link = 0),
                Change(NativeVaultCollection.SECOND, link = 0, progress = 0.4f),
                Change(NativeVaultCollection.FIRST, link = 1, progress = 0.75f),
                Change(NativeVaultCollection.SECOND, link = 1, rest = 0.5f),
                Change(NativeVaultCollection.FIRST, link = 2, rest = 0.1f),
                Change(NativeVaultCollection.FIRST, link = 2, progress = 0.35f),
                Change(NativeVaultCollection.FIRST, link = 2, progress = 0.7f),
                Change(NativeVaultCollection.SECOND, link = 3, rest = 0.5f),
                Change(NativeVaultCollection.SECOND, link = 3, rest = 0.1f),
            ),
            travel = 1.6f,
            rest = 0.6f,
            gap = 0.55f,
            order = listOf(0, 2, 3, 1),
            posts = listOf(
                Post(from = 0, NativeVaultCollection.FIRST, setOf(1, 2)),
                Post(from = 0, NativeVaultCollection.SECOND, setOf(1, 3)),
                Post(from = 1, NativeVaultCollection.FIRST, setOf(0, 2)),
            ),
        )
    }
}

/**
 * The changes on the [NativeVaultStage] and who is online, as time goes on, see [advance].
 *
 * Without relay storage, changes go directly between members who are both online: those for a member
 * who is offline wait. With it, the members are never online together. Each comes online, picks up
 * what the relay holds for them, leaves their own changes there, and goes offline.
 */
@Stable
internal class NativeVaultTraffic(private val plan: NativeVaultPlan) {
    /** A change that goes directly from one member to another. It is on its [link] while [moving]. */
    class DirectChange(
        val collection: NativeVaultCollection,
        var link: Int,
        var progress: Float,
        var rest: Float,
    ) {
        var moving = rest == 0f
    }

    /** A change that the relay has in one of its [slot]s until all of its [recipients] have it. */
    class HeldChange(
        val collection: NativeVaultCollection,
        val slot: Int,
        var recipients: Set<Int>,
    ) {
        /** `true` once it is at the relay, until the last recipient picks it up. */
        var held = false

        /** How far it shows in its slot, from 0 to 1. */
        var shown = 0f
    }

    /** A change on its way between a [member] and the relay. It has not left while [progress] is below 0. */
    class Flight(
        val member: Int,
        val change: HeldChange,
        val toRelay: Boolean,
        var progress: Float,
    )

    private val everybody = plan.order.toSet()

    /** The members who are online. */
    var online by mutableStateOf(everybody)
        private set

    /** How many changes wait to go to the member who is offline. */
    var waiting by mutableIntStateOf(0)
        private set

    /** How many changes waited last: [waiting], until it is 0. */
    var lastWaiting by mutableIntStateOf(0)
        private set

    /** Goes up with every change of the lists that follow, which are not observable by themselves. */
    private var frame by mutableIntStateOf(0)

    private val mutableDirect = plan.changes.map { DirectChange(it.collection, it.link, it.progress, it.rest) }

    val direct: List<DirectChange> get() = mutableDirect.also { frame }

    private val mutableHeld = mutableListOf<HeldChange>()

    val held: List<HeldChange> get() = mutableHeld.also { frame }

    private val mutableFlights = mutableListOf<Flight>()

    val flights: List<Flight> get() = mutableFlights.also { frame }

    private var relayStorage = false

    /** The time of the direct cycle, or of the turn at the relay, in seconds. */
    private var clock = 0f

    /** How long until the next change may leave along each link, in seconds. */
    private val gaps = FloatArray(plan.links.size)

    private var turn = 0

    /** Starts over, with [relayStorage] or without it. */
    fun restart(relayStorage: Boolean) {
        this.relayStorage = relayStorage
        clock = if (relayStorage) -START_DELAY else 0f
        turn = 0
        mutableHeld.clear()
        mutableFlights.clear()
        waiting = 0
        online = if (relayStorage) emptySet() else everybody
        frame++
    }

    /** Shows a still picture that says the same: everybody is online, or one is and the relay holds changes. */
    fun settle(relayStorage: Boolean) {
        restart(relayStorage)
        if (!relayStorage) return
        online = setOf(plan.order[1])
        plan.posts.take(2).mapIndexedTo(mutableHeld) { slot, post ->
            HeldChange(post.collection, slot, post.recipients).apply {
                held = true
                shown = 1f
            }
        }
    }

    /** Moves everything on by [seconds]. */
    fun advance(seconds: Float) {
        if (relayStorage) {
            advanceRelay(seconds)
        } else {
            advanceDirect(seconds)
        }
        frame++
    }

    private fun advanceDirect(seconds: Float) {
        clock = (clock + seconds) % DIRECT_CYCLE
        val farAway = clock > DIRECT_AWAY_FROM && clock < DIRECT_AWAY_TO
        online = if (farAway) everybody - plan.far else everybody
        for (i in gaps.indices) {
            gaps[i] -= seconds
        }
        var blocked = 0
        mutableDirect.forEach { change ->
            if (change.moving) {
                change.progress += seconds / plan.travel
                if (change.progress >= 1f) {
                    change.moving = false
                    change.link = plan.links[change.link].next
                    change.rest = plan.rest
                }
                return@forEach
            }
            change.rest -= seconds
            if (change.rest > 0f) return@forEach
            val link = plan.links[change.link]
            when {
                link.to !in online -> blocked++

                link.from in online && gaps[change.link] <= 0f -> {
                    gaps[change.link] = plan.gap
                    change.progress = 0f
                    change.moving = true
                }
            }
        }
        waiting = blocked
        if (blocked > 0) lastWaiting = blocked
    }

    private fun advanceRelay(seconds: Float) {
        val previous = clock
        clock += seconds
        if (clock >= TURN) {
            clock -= TURN
            turn = (turn + 1) % plan.order.size
        }
        val member = plan.order[turn]
        online = if (clock >= 0f && clock < TURN_AWAY) setOf(member) else emptySet()
        if (previous < TURN_PICK_UP && clock >= TURN_PICK_UP) pickUp(member)
        if (previous < TURN_POST && clock >= TURN_POST) post(member)
        mutableFlights.forEach { flight ->
            flight.progress += seconds / FLIGHT
            if (flight.toRelay && flight.progress >= 1f) flight.change.held = true
        }
        mutableFlights.removeAll { it.progress >= 1f }
        mutableHeld.forEach { change ->
            val step = seconds * SHOW_SPEED
            change.shown = (change.shown + if (change.held) step else -step).coerceIn(0f, 1f)
        }
        mutableHeld.removeAll { it.recipients.isEmpty() && it.shown == 0f }
    }

    private fun pickUp(member: Int) {
        mutableHeld
            .filter { it.held && member in it.recipients }
            .forEachIndexed { index, change ->
                change.recipients -= member
                // Everybody has it, so the relay deletes it.
                if (change.recipients.isEmpty()) change.held = false
                mutableFlights += Flight(member, change, toRelay = false, progress = -FLIGHT_STAGGER * index)
            }
    }

    private fun post(member: Int) {
        plan.posts.filter { it.from == member }.forEachIndexed { index, post ->
            val slot = (0 until RELAY_SLOTS).first { slot ->
                mutableHeld.none { it.slot == slot && it.recipients.isNotEmpty() }
            }
            val change = HeldChange(post.collection, slot, post.recipients)
            mutableHeld += change
            mutableFlights += Flight(member, change, toRelay = true, progress = -FLIGHT_STAGGER * index)
        }
    }

    companion object {
        /** How many changes the relay has room for on the stage. */
        const val RELAY_SLOTS = 3

        // Without relay storage, in seconds: one cycle, and when in it the far member is offline.

        private const val DIRECT_CYCLE = 10.5f

        private const val DIRECT_AWAY_FROM = 3f

        private const val DIRECT_AWAY_TO = 7.4f

        // With relay storage, in seconds: one turn, and what the member does when. They go offline
        // before the turn is over, so for a moment nobody is online.

        private const val START_DELAY = 0.1f

        private const val TURN = 3.1f

        private const val TURN_PICK_UP = 0.35f

        private const val TURN_POST = 1.35f

        private const val TURN_AWAY = 2.5f

        private const val FLIGHT = 0.8f

        /** How far behind the one before it a change flies, as a part of the flight. */
        private const val FLIGHT_STAGGER = 0.24f

        private const val SHOW_SPEED = 6f
    }
}
