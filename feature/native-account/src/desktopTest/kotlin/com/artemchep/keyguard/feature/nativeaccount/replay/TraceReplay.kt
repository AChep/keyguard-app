package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.EntryOffer
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.keep.erase
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.takeEntry
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A replay that gave another answer than the trace. */
class ReplayMismatch(message: String) : AssertionError(message)

/**
 * Replays one trace through the module's rules: builds the typed values from its
 * objects, applies each event, and compares every answer, and every snapshot part by part,
 * see [TraceWorld]. After each event it hands [observe] the event's index and what each device
 * holds then.
 *
 * Every part a rule of the module decides is judged by that rule: the device's taking of a
 * statement or an entry, erasing, the giver's side of an offer and each hand-over as one bundle
 * ([GivingJudge], [BundleJudge]), the writer's `write` and `sign` with what a device holds after
 * its own write ([WriterJudge], [HostStatementJudge]), the mailbox's items, their arrival and
 * the state they leave ([MailboxJudge], [MailboxStateJudge]), asking, and the kept copies
 * ([CopyJudge]). What is applied from the trace is counted with its reason, and every reason is
 * on the fence's list with its verdict ([ReplayFence.APPLIED]): what the harness sets itself,
 * what a modified app chooses, and what the model has not or no history holds.
 *
 * @param judgeCopies compare the kept copies with the trace; without, [CopyJudge] only records
 * them.
 */
class TraceReplay(
    private val name: String,
    trace: JsonObject,
    private val tally: Tally,
    private val observe: (event: Int, holdings: Map<Int, Holdings>) -> Unit = { _, _ -> },
    judgeCopies: Boolean = true,
) {
    private val head = trace.getValue("head").jsonObject
    private val events = trace.getValue("events").jsonArray
    private val world = TraceWorld(
        account = Account(host = head.id("host"), type = accountType(head.string("account"))),
        fail = ::fail,
    )
    private val givers = GiverSide(world.asHolder)
    private val writer = WriterJudge(world, tally, ::fail)
    private val giving = GivingJudge(world, tally, ::fail)
    private val bundles = BundleJudge(world, tally, ::fail)
    private val mailbox = MailboxJudge(world, tally, ::fail)
    private val mailboxState = MailboxStateJudge(world, tally, ::fail)

    /** An item that arrived, judged once what it brought was taken: its receiver, the item, the event that ends it. */
    private var arrival: Triple<Int, Int, Int>? = null

    /** The kept copies: judged where the model runs with them, a scripted history that has a `copy` among them. */
    val keptCopies = CopyJudge(
        world = world,
        tally = tally,
        fail = ::fail,
        judged = head.string("suite") == "copies" ||
            events.any { it.jsonObject["ev"]?.jsonPrimitive?.content == "copy" },
        compare = judgeCopies,
    )
    private var index = 0
    private var kind = ""

    fun run() {
        require(head.int("format") == 1) { "$name: a trace of format ${head["format"]}" }
        world.onCompare = mailboxState::compare
        for ((i, element) in events.withIndex()) {
            val event = element.jsonObject
            index = i
            kind = event.string("ev")
            try {
                bundles.before(event)
                keptCopies.before(kind)
                replay(event)
            } catch (e: IllegalArgumentException) {
                fail("the trace does not read: ${e.message}")
            } catch (e: NoSuchElementException) {
                fail("the trace names what it does not have: ${e.message}")
            }
            if (kind != "end") {
                world.expect(event["after"]?.jsonObject)
                world.compare()
            }
            arrival?.takeIf { it.third == i }?.let { (handle, item) ->
                arrival = null
                mailboxState.arrived(handle, item, world.snapshots.getValue(handle), bundles.read[item])
            }
            observe(i, world.holdings())
        }
        bundles.end()
        tally.files += 1
        tally.events += events.size
        tally.snapshots += world.snapshotsCompared
    }

    @Suppress("CyclomaticComplexMethod") // One branch for each kind of event.
    private fun replay(event: JsonObject) {
        when (kind) {
            "obj" -> {
                world.addObject(event)
                tally.applied("obj: the typed values built")
            }

            "amend" -> {
                world.amendObject(event)
                tally.applied("amend: an object changed by a script")
            }

            "device", "restore", "clone" -> {
                world.addDevice(event.int("d"), event.id("person"))
                tally.applied("$kind: the harness's own")
            }

            "hold" -> hold(event)

            "sign" -> writer.sign(event)

            "write" -> write(event)

            "state" -> state(event)

            "offer", "take" -> offer(event)

            "erase" -> erase(event)

            "end" -> {
                world.expect(event["after"]?.jsonObject)
                world.compare(all = true)
                tally.applied("end")
            }

            "devs" -> {
                giving.devs(event)
                tally.applied("devs: the harness's own")
            }

            "ask" -> giving.ask(event)

            "arrive" -> {
                bundles.arrive(event)
                arrival = Triple(event.int("d"), event.int("item"), arrivalEnds(events, index))
            }

            "leave" -> {
                giving.leave(event)
                mailbox.leave(event)
                bundles.left(event)
                mailboxState.left(event)
            }

            "copy" -> keptCopies.copy(event)

            "merge" -> keptCopies.merge(event)

            else -> tally.applied(NOT_JUDGED[kind] ?: fail("an event this replay does not know"))
        }
    }

    // ------------------------------------------------------------------ applied from the trace

    /** What a device holds changed outside the rules (`hold`): counted by why. */
    private fun hold(event: JsonObject) {
        val handle = event.int("d")
        val delta = event["after"]?.jsonObject?.get(handle.toString())?.jsonObject
        val device = world.applyHoldings(handle, delta)
        // A `stale` change keeps the answers the device had.
        if (event.flag("stale")) device.stale = true else device.recompute()
        val why = event.string("why").substringAfterLast('/')
        tally.applied(
            when {
                device.modified -> "hold: a modified app keeps what it likes"
                why in RESTORED -> "hold: a store restored from a backup, or cloned"
                delta?.containsKey("id") == true -> "hold: enrolment, the device's own deviceAdd and id"
                why in NEW_DEVICE -> "hold: a new device starts with another device's store"
                else -> "hold: a script sets what the device holds"
            },
        )
    }

    // ------------------------------------------------------------------ the writer, judged

    /**
     * Judges the write from what the device held before it. An honest device then holds the
     * entry written, its payload where the change sets a value (`write.FinishedEntry`), and ends
     * the plan's chain at it, `tip` (`write.Finished`: the device records the last entry it
     * wrote of the chain); a modified app's holds what the trace says.
     */
    private fun write(event: JsonObject) {
        val handle = event.int("d")
        val device = world.device(handle)
        if (!event.isPresent("id")) {
            if (event.flag("honest")) {
                writer.nothingWritten(device, event.idOrNull("auth"))
            } else {
                tally.applied("write: a modified app wrote nothing")
            }
            return
        }
        val given = event["given"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        val header = world.entries.getValue(event.id("id"))
        val chain = writer.write(device, header, event.flag("honest"), given)
        if (chain == null) {
            world.applyHoldings(handle, event["after"]?.jsonObject?.get(handle.toString())?.jsonObject).recompute()
            return
        }
        val held = device.holdings
        val sets = header.change.set.isNotEmpty()
        device.holdings = held.copy(
            headers = held.headers + (header.id to header),
            payloads = if (sets) held.payloads + header.id else held.payloads,
        )
        device.chainEnds = device.chainEnds + (chain.auth.toString() to header.id.toString())
        device.recompute()
        world.changed(handle)
        tally.judged("write: what the device holds after, the entry, its payload and tip (the plan's chain)")
    }

    /**
     * The mailbox's state after an item arrived: only the mailbox's parts, which
     * [MailboxStateJudge] judges with the snapshots and once the arrival ends.
     */
    private fun state(event: JsonObject) {
        for ((handle, delta) in event["after"]?.jsonObject.orEmpty()) {
            val parts = delta.jsonObject.keys - MAILBOX_PARTS
            if (parts.isNotEmpty()) fail("device $handle: a state that changes $parts")
        }
        tally.judged("state: the mailbox's parts alone, judged by MailboxStateJudge")
    }

    // ------------------------------------------------------------------ judged

    private fun offer(event: JsonObject) {
        val handle = event.int("d")
        val id = event.id("id")
        val expected = event.string("r")
        val answer = when (event.string("what")) {
            "s" -> if (id in world.future) {
                // The codec refuses an unknown kind before any statement rule runs.
                tally.applied("offer s: unknown kind refused before judgement")
                StatementAnswer.Refuse.traceName()
            } else {
                offerStatement(handle, world.statements.getValue(id))
            }

            else -> offerEntry(world.device(handle), world.entries.getValue(id), event)
        }
        world.changed(handle)
        if (answer != expected) fail("answer: computed $answer, expected $expected")
    }

    private fun offerStatement(
        handle: Int,
        statement: Statement,
    ): String {
        val device = world.device(handle)
        val before = device.holdings
        val beforeState = if (device.stale) AccountState.of(before) else device.answers.state
        val taken = takeStatement(device.holdings, statement)
        giving.statement(before, device, statement, taken.answer, taken.holdings)
        device.holdings = taken.holdings
        if (taken.answer == StatementAnswer.Take || taken.answer == StatementAnswer.Keep) device.recompute()
        if (taken.answer == StatementAnswer.Take) {
            keptCopies.statementTaken(
                handle = handle,
                statement = statement,
                before = before,
                beforeState = beforeState,
                after = device.holdings,
                answers = device.answers,
                offered = kind == "offer",
            )
        }
        tally.judged("$kind s: takeStatement")
        return taken.answer.traceName()
    }

    /**
     * An entry offered. In a session or a mailbox item the answer compared is the module's, by
     * `give` ([GivingJudge.entry]); the model's giver side ([GiverSide]) is worked out beside it
     * and must agree, and where the device's own rule decides, `takeEntry` must give the same
     * answer and makes the holdings. A `take` is a rule called by a script, with no giver: the
     * rule alone.
     */
    private fun offerEntry(
        device: ReplayedDevice,
        header: EntryHeader,
        event: JsonObject,
    ): String {
        if (kind != "offer") return ruled(device, header, event)
        giving.comes(device, header, event)
        val module = giving.entry(device, header, event)
        val offeredBy = OfferedBy(
            holders = (event.intList("cands") ?: listOf(event.int("giver"))).map(world::device),
            routed = event.flag("routed"),
            inItem = event.isPresent("item"),
        )
        val model = givers.answerBeforeTheRule(device, header, offeredBy)
        model?.let { tally.judged(it.why) }
        if (module != null && !module.agrees(model)) {
            fail("the giver side: by give ${module.answer}, the model's way ${model?.answer ?: "by the device's rule"}")
        }
        return when {
            // A modified app's device, or one not enrolled: the giver side the model's way.
            module == null -> model?.answer ?: ruled(device, header, event)

            module.beforeTheRule -> module.answer

            else -> ruled(device, header, event).also { ruled ->
                if (ruled != module.answer) fail("takeEntry answers $ruled, give ${module.answer}")
            }
        }
    }

    /** The device's own rule, `takeEntry`, which makes the holdings after the offer. */
    private fun ruled(
        device: ReplayedDevice,
        header: EntryHeader,
        event: JsonObject,
    ): String {
        val byId = event.flag("byid")
        val inItem = event.isPresent("item")
        val taken = takeEntry(device.holdings, device.answers, EntryOffer(header, event.flag("pay"), byId))
        device.holdings = taken.holdings
        if (taken.answer == EntryAnswer.Take) device.recompute()
        val how = when {
            byId -> "by id"
            inItem -> "in a mailbox item"
            else -> "of a chain"
        }
        tally.judged("$kind e $how: takeEntry")
        return taken.answer.traceName()
    }

    private fun erase(event: JsonObject) {
        val handle = event.int("d")
        val device = world.device(handle)
        val answers = device.answers
        val erased = erase(device.holdings, answers.state, answers.headers, answers.fields)
        device.holdings = erased.holdings
        world.changed(handle)
        val computed = erased.answer.map { it.toString() }.sorted()
        val expected = event["gone"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        if (computed != expected) fail("erased: computed $computed, expected $expected")
        tally.judged("erase")
    }

    private fun fail(what: String): Nothing = throw ReplayMismatch("$name, event $index ($kind): $what")

    private companion object {
        /** The events no rule decides, and that change nothing a device holds. */
        val NOT_JUDGED = mapOf(
            "backup" to "backup: the harness's own",
        )

        /** A `hold`'s last step of why: a device restored onto itself from a backup, cloned, or a branch. */
        val RESTORED = setOf("restore", "clone", "a_branch")

        /** A `hold`'s last step of why: a new device starts with another device's store, as the model makes one. */
        val NEW_DEVICE = setOf("new_device", "new_person")

        /** The parts of the mailbox's state. */
        val MAILBOX_PARTS = setOf("waits", "items", "took")
    }
}

private fun JsonObject?.orEmpty(): JsonObject = this ?: JsonObject(emptyMap())

/**
 * The last event of the arrival at [at] of [events]: the offers of its hand-over (one `b`, which
 * its first offer gives), the erasing and kept copies they lead to, and the `state` after them.
 */
private fun arrivalEnds(
    events: JsonArray,
    at: Int,
): Int {
    val b = events.getOrNull(at + 1)?.jsonObject?.takeIf { it.string("ev") == "offer" }?.present("b")
    val inside = { event: JsonObject ->
        when (event.string("ev")) {
            "offer", "take" -> b != null && event.present("b") == b
            "erase", "copy" -> !event.isPresent("b")
            "state" -> true
            else -> false
        }
    }
    var end = at
    val endsHere = { i: Int -> events[i].jsonObject.string("ev") == "state" }
    while (end + 1 < events.size && !endsHere(end) && inside(events[end + 1].jsonObject)) end += 1
    return end
}

/** The module's answer before the device's rule is the model's giver side's, [model]; both or neither decide. */
private fun GivingJudge.ModuleAnswer.agrees(model: GiverAnswer?): Boolean =
    beforeTheRule == (model != null) && (model == null || model.answer == answer)
