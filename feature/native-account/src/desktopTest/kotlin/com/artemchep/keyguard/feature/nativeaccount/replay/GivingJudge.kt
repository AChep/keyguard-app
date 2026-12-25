package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.mayRead
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedHeader
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedObject
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeAnswer
import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.namedClosure
import com.artemchep.keyguard.feature.nativeaccount.give.takeObjects
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.give.takingDifference
import com.artemchep.keyguard.feature.nativeaccount.keep.lossBy
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Judges what the package `give` decides against the trace: every
 * offer again through the by-index intake beside the whole-account rules, the giver's side
 * of a session's offer (`may_give` on routed offers, the private part's givers, the taking
 * rule's removals) by the module's functions, the headers that come with an entry, what a
 * mailbox item a giver leaves holds and names, and whom a device asks for a named header.
 */
class GivingJudge(
    private val world: TraceWorld,
    private val tally: Tally,
    private val fail: (String) -> Nothing,
) {
    /** The devices of the world, by handle, as the last `devs` event gave them. */
    private var devs: List<Int> = emptyList()

    fun devs(event: JsonObject) {
        devs = event.intList("devs").orEmpty()
    }

    // ------------------------------------------------------------------------ offers

    /** A statement offered: [takeStatements] by index gives what [takeStatement] gave. */
    fun statement(
        before: Holdings,
        device: ReplayedDevice,
        statement: Statement,
        answer: StatementAnswer,
        after: Holdings,
    ) {
        val questions = MemoryGiveQuestions.of(before, device.answers)
        val taken = takeStatements(questions, listOf(statement))
        takingDifference(questions, listOf(statement))?.let { fail("by index, against takeStatements before: $it") }
        if (taken.answers[statement.id] != answer) {
            fail("by index, the statement's answer is ${taken.answers[statement.id]}, the whole rule's $answer")
        }
        if (taken.statements != StatementsHeld.of(after)) {
            fail("by index, the statements held differ from the whole rule's")
        }
        val loss = lossBy(StatementsHeld.of(before), statement, taken.statements)
            .takeIf { answer == StatementAnswer.Take }
        if (taken.losses != listOfNotNull(loss)) {
            fail("by index, the losses are ${taken.losses}, the statement's own ${listOfNotNull(loss)}")
        }
        tally.judged("offer s by index: give.takeStatements, as takeStatement")
    }

    /**
     * The module's answer to an offer of an entry in a session or a mailbox item, worked out by
     * `give` alone: each holder the history offers it from is checked as the model's `Run.step`
     * does, by the module's [PeerView] (who gets what, the private part's givers) and
     * [takeObjects] (the taking rule with the removals the holder names, then the device's rule).
     * This is the answer the replay compares with the trace's. A device whose answers the trace
     * left stale is judged by those answers, as the model's is. Null where it is not judged: a
     * modified app's device, which takes a private part from anyone, and a device not enrolled.
     */
    fun entry(
        receiver: ReplayedDevice,
        header: EntryHeader,
        event: JsonObject,
    ): ModuleAnswer? {
        val device = receiver.holdings.device
        val why = when {
            receiver.modified -> "a modified app's device takes from anyone"
            device == null -> "a device not enrolled"
            else -> null
        }
        if (why != null || device == null) {
            tally.applied("offer e by index: not judged, $why")
            return null
        }
        val offer = Offer(event)
        val answers = (event.intList("cands") ?: listOf(event.int("giver")))
            .map(world::device)
            .mapNotNull { holder -> answerFrom(holder, receiver, device, header, offer) }
        val computed = combined(answers)
        count(offer, computed, answers)
        val ruled = answers.any { it != IntakeAnswer.NotOwn && it != IntakeAnswer.WaitsForRemovals }
        return ModuleAnswer(computed, beforeTheRule = !ruled)
    }

    /**
     * The module's answer to an entry offered, [answer] as the trace writes it; [beforeTheRule]
     * where no holder's answer came from the device's own rule: `notown`, a `wait` for the
     * giver's removals, or no holder that may give it.
     */
    data class ModuleAnswer(
        val answer: String,
        val beforeTheRule: Boolean,
    )

    private fun count(
        offer: Offer,
        computed: String,
        answers: List<IntakeAnswer>,
    ) {
        tally.judged("offer e by give (${offer.how}): PeerView, takeObjects")
        if (offer.routed && !offer.inItem) tally.judged("offer e routed: may_give by PeerView.mayHand")
        if (computed == "notown") tally.judged("offer e notown: by takeObjects")
        val removalsOnly = answers.all { it == IntakeAnswer.NotOwn || it == IntakeAnswer.WaitsForRemovals }
        if (computed == "wait" && removalsOnly) {
            tally.judged("offer e wait for the giver's removals: by PeerView.removalsOf and takeObjects")
        }
    }

    /**
     * The answer of `Run.step` from each holder's: `notown` where every holder is not one of
     * the device's own, `wait` where every other one's removals are missing, else the rule's.
     * Holders whose rules answer differently fail the replay.
     */
    private fun combined(answers: List<IntakeAnswer>): String {
        val own = answers.filter { it != IntakeAnswer.NotOwn }
        val ruled = own.filter { it != IntakeAnswer.WaitsForRemovals }
        return when {
            answers.isNotEmpty() && own.isEmpty() -> "notown"
            own.isEmpty() -> "none"
            ruled.isEmpty() -> "wait"
            ruled.distinct().size > 1 -> fail("by give, the holders' answers differ: $ruled")
            else -> ruled.first().traceName()
        }
    }

    /** How an entry was offered (the `offer` event). */
    private class Offer(event: JsonObject) {
        val inItem = event.isPresent("item")
        val routed = event.flag("routed")
        val byId = event.flag("byid")
        val pay = event.flag("pay")
        val how = when {
            byId -> "by id"
            inItem -> "in a mailbox item"
            routed -> "routed"
            else -> "of a chain"
        }
    }

    /**
     * What [receiver] answers to [header] from [holder], as `Run.step` filters the holders: null
     * where the holder may not give it (routed, or a private part's), else the module's answer.
     */
    private fun answerFrom(
        holder: ReplayedDevice,
        receiver: ReplayedDevice,
        device: Id,
        header: EntryHeader,
        offer: Offer,
    ): IntakeAnswer? {
        val view = PeerView(StatementsHeld.of(holder.holdings), device, receiver.holdings.person)
        val private = view.privatePartOf(header) != null
        val routedAway = offer.routed && (header.id !in holder.holdings.headers || !mayGive(view, holder, header))
        val privateAway = private && !holder.modified && !view.mayHand(header)
        if (!offer.inItem && (routedAway || privateAway)) return null
        val writer = holder.holdings.statement(header.device)?.by
        val removals = if (offer.inItem) emptyMap() else view.removalsOf(setOfNotNull(writer))
        val giver = holder.holdings.device ?: fail("a holder that is not enrolled")
        val questions = MemoryGiveQuestions.of(receiver.holdings, receiver.answers)
        val obj = if (offer.byId) {
            ArrivedObject.named(ArrivedHeader.Opened(header))
        } else {
            ArrivedObject.entry(ArrivedHeader.Opened(header), offer.pay)
        }
        return takeObjects(questions, giver, removals, listOf(obj)).objects.single().answer
    }

    /**
     * `Run.may_give` by [view]; where the holder holds the header by id without its `auth`, the
     * model reads the collection from the world and the module gives nothing: that case is judged
     * as the model does, and counted.
     */
    private fun mayGive(
        view: PeerView,
        holder: ReplayedDevice,
        header: EntryHeader,
    ): Boolean {
        if (holder.holdings.holdsStatement(header.auth)) return view.mayHand(header)
        val collection = world.asHolder.collectionOf(header)
        val part = world.asHolder.privatePartOf(collection)
        val person = view.person
        val model = if (part != null) {
            view.state.isActiveDeviceOf(view.peer, part)
        } else {
            view.isActive && person != null && view.state.accessOf(person, collection) != null
        }
        tally.judged("offer e routed: a holder without the header's auth, as the model reads it (place 7)")
        if (model && !view.mayHand(header)) tally.judged("offer e routed: place 7, which the module does not give")
        return model
    }

    /**
     * The headers that come with an entry in a session (`Run.comes`): from the giver that handed
     * it, those it names that the device lacks, and the ones those name. The model's sessions do
     * not apply who gets what here; the module does, so the module's are those of the model
     * that the giver may hand the device, followed only through such headers.
     */
    fun comes(
        receiver: ReplayedDevice,
        header: EntryHeader,
        event: JsonObject,
    ) {
        if (event.flag("byid") || event.isPresent("item") || !event.isPresent("src")) return
        val device = receiver.holdings.device ?: return
        val giver = world.device(event.int("src"))
        val expected = event.ids("comes")
        val view = PeerView(StatementsHeld.of(giver.holdings), device, receiver.holdings.person)
        val lookup = giver.holdings.headers::get
        val held = receiver.holdings.headers
        val all = namedClosure(header, lookup, view, { true }, { it.id in held }, emptySet()).map { it.id }.toSet()
        if (all != expected) fail("comes: the module's closure is $all, the trace's $expected")
        val allowed = namedClosure(header, lookup, view, view::mayHand, { it.id in held }, emptySet()).map { it.id }
        tally.judged("offer e comes: give.namedClosure, as Run.comes")
        if (allowed.size != all.size) tally.judged("offer e comes: headers the model hands and who gets what does not")
    }

    // ------------------------------------------------------------------------ the mailbox

    /** A `leave`: what an item of entries holds and names is what `give` makes; a statement goes only where allowed. */
    fun leave(event: JsonObject) {
        val giver = world.device(event.int("G"))
        val receiver = world.device(event.int("X"))
        val device = receiver.holdings.device
        if (giver.modified || device == null) {
            tally.applied("leave: " + if (giver.modified) "a modified app's item" else "a receiver not enrolled")
            return
        }
        val view = PeerView(StatementsHeld.of(giver.holdings), device, receiver.holdings.person)
        event.idOrNull("s")?.let { id ->
            if (!view.mayHand(world.statements.getValue(id))) fail("leave: a statement who gets what does not allow")
            tally.judged("leave s: PeerView.mayHand")
        }
        val entries = event.jsonArray("es").map {
            giver.holdings.headers[it] ?: fail("leave: an entry the giver lacks")
        }
        if (entries.isEmpty()) return
        if (!entries.all(view::mayHand)) fail("leave: an entry who gets what does not allow")
        val es = entries.map { it.id }.toSet()
        val lookup = giver.holdings.headers::get
        val named = entries
            .flatMap { namedClosure(it, lookup, view, view::mayHand, { false }, es) }
            .distinctBy { it.id }
        val hs = named.map { it.id }.toSet()
        if (hs != event.ids("hs")) fail("leave: the headers that come are $hs, the trace's ${event.ids("hs")}")
        val kv = (entries + named).map { it.device }.filter(giver.holdings::holdsStatement).toSet()
        if (kv != event.ids("kv")) fail("leave: the deviceAdd statements are $kv, the trace's ${event.ids("kv")}")
        val writers = (entries + named).mapNotNull(view::writerOf).toSet()
        val names = view.removalsOf(writers).flatMap { (signer, ids) -> ids.map { signer to it } }.toSet()
        val expected = event.getValue("names").jsonArray.map { pair ->
            val (signer, id) = pair.jsonArray.map { traceId(it.jsonPrimitive.content) }
            signer to id
        }.toSet()
        if (names != expected) fail("leave: the removals named are $names, the trace's $expected")
        val pl = es.filter { it in giver.holdings.payloads }.toSet()
        if (pl != event.ids("pl")) fail("leave: the payloads are $pl, the trace's ${event.ids("pl")}")
        tally.judged("leave es: hs, kv, names, pl by give (namedClosure, removalsOf)")
    }

    // ------------------------------------------------------------------------ asking

    /**
     * The collections [cols] of an `ask` are, for one header the device lacks, the collections of
     * the items that lack it and that it asks for: of
     * no private part and no item a `purge` names, of a collection it reads. The event does not
     * say which header: some header the device lacks must give exactly [cols].
     */
    private fun askedFor(
        device: ReplayedDevice,
        cols: Set<Id>,
    ) {
        val answers = device.answers
        val holdings = device.holdings
        val state = answers.state
        val asked = answers.fields.lacking.entries
            .filter { (item, _) ->
                holdings.privatePartOf(item.collection) == null && item !in state.purged &&
                    mayRead(item.collection, holdings, state, answers.keys)
            }
            .flatMap { (item, lacks) -> lacks.map { it to item.collection } }
            .groupBy({ it.first }, { it.second })
            .values
            .map { it.filterNotNull().toSet() }
        if (cols !in asked) fail("ask: for $cols, where the device lacks headers of ${asked.distinct()}")
        tally.judged("ask: cols, the collections of the items that lack one header, by DeviceAnswers and mayRead")
    }

    /**
     * An `ask`: the collections it asks for are those of the items that lack one header, by the
     * device's answers; the devices it asks are those [PeerView.askWhom] and its holdings give.
     */
    fun ask(event: JsonObject) {
        val handle = event.int("d")
        val asker = world.device(handle).holdings
        val statements = StatementsHeld.of(asker)
        val cols = event.ids("cols")
        if (cols.any { asker.privatePartOf(it) != null }) {
            tally.applied("ask: for a private part, which no rule asks for")
            return
        }
        askedFor(world.device(handle), cols)
        val view = PeerView(statements, asker.device ?: fail("ask: a device not enrolled"))
        val who = cols.flatMap(view::askWhom).toSet()
        val whom = devs.filter { other ->
            val holdings = world.device(other).holdings
            val id = holdings.device
            val known = id != null && id != asker.device && asker.holdsStatement(id)
            other != handle && known && holdings.person in who
        }
        val expected = event.intList("whom").orEmpty()
        if (whom != expected) fail("ask: whom is $whom, the trace's $expected")
        tally.judged("ask: whom, by PeerView.askWhom and the deviceAdd held")
    }
}

private fun JsonObject.jsonArray(key: String) = get(key)?.jsonArray?.map { traceId(it.jsonPrimitive.content) }.orEmpty()

private fun IntakeAnswer.traceName(): String = when (this) {
    IntakeAnswer.Take -> "take"
    IntakeAnswer.Have -> "have"
    IntakeAnswer.Payload -> "payload"
    IntakeAnswer.Refetch -> "refetch"
    IntakeAnswer.Wait -> "wait"
    IntakeAnswer.Refuse -> "refuse"
    IntakeAnswer.Outside -> "outside"
    IntakeAnswer.NoKey -> "nokey"
    IntakeAnswer.Stopped -> "stopped"
    IntakeAnswer.NotOwn -> "notown"
    IntakeAnswer.WaitsForRemovals -> "wait"
    IntakeAnswer.Deferred -> "deferred"
    IntakeAnswer.Copy -> "copy"
}
