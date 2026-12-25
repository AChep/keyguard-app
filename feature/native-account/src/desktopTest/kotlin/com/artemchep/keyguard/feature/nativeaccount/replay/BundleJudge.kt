package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedBundle
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedEntry
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedHeader
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedNamed
import com.artemchep.keyguard.feature.nativeaccount.give.BundleTaken
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeAnswer
import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectKind
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.mailboxGiver
import com.artemchep.keyguard.feature.nativeaccount.give.takeBundle
import com.artemchep.keyguard.feature.nativeaccount.give.takeItem
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.give.takingDifference
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Judges each hand-over of a trace (one session, one call of `give` or one mailbox item) again
 * as one bundle: the device's state before it, the hand-over's statements by
 * `give.takeStatements`, then its entries and the headers that come with them by
 * `give.takeBundle` at once. What the trace answered offering them one after the other is what
 * the bundle must answer, object by object, and the headers taken must be the same. A mailbox
 * item's goes through `give.takeItem`, the function the app calls, with the removals the items
 * of the hand-over named when they were left (`leave`).
 *
 * Each `arrive` is judged first, before any statement of its item is taken: whether the format
 * reads the item, by `give.mailboxGiver` against the receiver's state then, which must be
 * whether it holds the giver's `deviceAdd`, counting or kept beside a header. An item of
 * statements alone is judged so too. An item is counted once, and its arrivals again apart. The
 * model has no such rule: it takes an item the format does not read. Those items are counted
 * with what they held, and their entries are judged as the model's, by `give.takeBundle`.
 *
 * A difference fails the replay. A hand-over it does not judge is counted, with why, in the
 * tally the test prints.
 */
class BundleJudge(
    private val world: TraceWorld,
    private val tally: Tally,
    private val fail: (String) -> Nothing,
) {
    private class Group(
        val b: Int,
        val handle: Int,
        val before: Holdings,
        val judged: Boolean,
    ) {
        val statements = mutableListOf<Id>()
        val entries = mutableListOf<JsonObject>()
    }

    private var group: Group? = null

    /** The hand-over judged last was a mailbox item's, and went through `give.takeItem`. */
    private var inItemByTakeItem = false

    /** The removals each mailbox item named, by the trace's number of the item, as it was left. */
    private val itemRemovals = HashMap<Int, Map<Id, List<Id>>>()

    /** Each mailbox item's giver, its device id when it left it, null where it was not enrolled; and what it held. */
    private val itemGivers = HashMap<Int, Pair<Id?, String>>()

    /** Whether the format read each mailbox item, at its latest arrival. */
    private val itemRead = HashMap<Int, Boolean>()

    /** The mailbox items that arrived, each once, by its number and its receiver. */
    private val arrived = HashSet<Pair<Int, Int>>()

    /** By item, whether the format read it at its latest arrival; absent where that was not judged. */
    val read: Map<Int, Boolean> get() = itemRead

    /** A `leave`: the removals its item names, its giver, and what it holds. */
    fun left(event: JsonObject) {
        val item = event.int("item")
        itemRemovals[item] = event.getValue("names").jsonArray
            .map { pair -> pair.jsonArray.map { traceId(it.jsonPrimitive.content) } }
            .groupBy({ it[0] }, { it[1] })
        val held = when {
            event.isPresent("s") -> "a statement"
            event.getValue("es").jsonArray.isNotEmpty() -> "entries"
            else -> "ends alone"
        }
        itemGivers[item] = world.device(event.int("G")).holdings.device to held
    }

    /**
     * An `arrive`, before any statement of its item is taken: whether the format reads it, by
     * `give.mailboxGiver`, and that this is whether the receiver holds the giver's `deviceAdd`.
     */
    fun arrive(event: JsonObject) {
        val item = event.int("item")
        val handle = event.int("d")
        val again = if (arrived.add(item to handle)) "arrive" else "arrive again"
        val receiver = world.device(handle)
        val (giver, held) = itemGivers[item] ?: fail("an item arrived that was not left")
        if (giver == null || receiver.holdings.device == null) {
            itemRead.remove(item)
            tally.applied("$again: not judged, a giver or a receiver not enrolled")
            return
        }
        val before = receiver.holdings
        val read = mailboxGiver(StatementsHeld.of(before), giver) != null
        val holds = before.statements[giver] is DeviceAdd || before.keptBeside[giver] is DeviceAdd
        if (read != holds) fail("item $item: read $read by give.mailboxGiver, and its giver's deviceAdd held $holds")
        itemRead[item] = read
        tally.judged("$again: whether the format reads the item, by give.mailboxGiver before its statements")
        if (!read) {
            val why = if (giver in before.foundVoid) "found void" else "not held"
            tally.applied("$again: giver's deviceAdd $why, an item the format does not read, the model takes: $held")
        }
    }

    /** Before [event] is replayed: a hand-over ends at an event of another, and one starts at its first offer. */
    fun before(event: JsonObject) {
        val b = event.present("b")?.jsonPrimitive?.int
        val kind = event.string("ev")
        val current = group
        val inside = b == current?.b || (b == null && kind == "erase")
        if (current != null && !inside) finish(current)
        if (b != null && kind == "offer") offer(b, event)
    }

    private fun offer(
        b: Int,
        event: JsonObject,
    ) {
        val handle = event.int("d")
        val now = group ?: world.device(handle).let { device ->
            val judged = !device.modified && device.holdings.device != null
            Group(b, handle, device.holdings, judged).also { group = it }
        }
        when {
            handle != now.handle -> group = Group(now.b, now.handle, now.before, judged = false)
            event.string("what") == "s" -> now.statements += event.id("id")
            else -> now.entries += event
        }
    }

    /** The trace ended: a hand-over still open is judged. */
    fun end() {
        group?.let(::finish)
    }

    private fun finish(group: Group) {
        this.group = null
        if (group.entries.isEmpty()) return
        val size = if (group.entries.size > 1) "of several entries" else "of one entry"
        val why = skipWhy(group)
        if (why != null) {
            tally.applied("bundle $size: not judged, $why")
            return
        }
        val differences = judge(group)
        if (differences.isNotEmpty()) fail("the hand-over b=${group.b} as one bundle: ${differences.joinToString()}")
        tally.judged("bundle $size: give.takeBundle answers as the offers one after the other")
        if (inItemByTakeItem) tally.judged("bundle $size in a mailbox item: give.takeItem, with the removals it named")
    }

    private fun skipWhy(group: Group): String? {
        val givers = group.entries.map { it.present("src") ?: it.present("giver") }.toSet()
        return when {
            !group.judged -> "a modified app's device, or one not enrolled, or offers to two devices"
            group.entries.any { it.isPresent("cands") && !it.isPresent("src") } -> "the holders the model looks through"
            givers.size != 1 || null in givers -> "more than one giver"
            else -> null
        }
    }

    /** The differences between the bundle's answers and the trace's, each named. */
    private fun judge(group: Group): List<String> {
        val giverHandle = group.entries.first().let { (it.present("src") ?: it.present("giver"))!!.jsonPrimitive.int }
        val giver = world.device(giverHandle)
        val giverId = giver.holdings.device ?: return listOf("a giver not enrolled")
        val receiver = world.device(group.handle)
        val statements = group.statements.map(world.statements::getValue)
        val before = MemoryGiveQuestions.of(group.before)
        val taken = takeStatements(before, statements)
        val difference = takingDifference(before, statements)
        val held = group.before.copy(
            statements = taken.statements.statements,
            keptBeside = taken.statements.keptBeside,
            foundVoid = taken.statements.foundVoid,
        )
        val headers = group.entries.map { world.entries.getValue(it.id("id")) }
        val (bundle, answered) = bundleOf(group.entries, headers)
        val inItem = group.entries.any { it.isPresent("item") }
        inItemByTakeItem = false
        val questions = MemoryGiveQuestions.of(held)
        val result = if (inItem) {
            ofItem(group.entries, questions, giverId, bundle, answered)
        } else {
            val view = PeerView(StatementsHeld.of(giver.holdings), checkNotNull(held.device), held.person)
            val removals = view.removalsOf(headers.mapNotNull { giver.holdings.statement(it.device)?.by }.toSet())
            takeBundle(questions, giverId, bundle.copy(removals = removals), asked = answered)
        }
        val out = mutableListOf<String>()
        difference?.let { out += "the bundle's statements against takeStatements before: $it" }
        // The k-th offer of a header as one kind is the k-th object of the bundle of that header and kind.
        val objects = result.objects.groupBy { it.id to it.kind }.mapValues { it.value.toMutableList() }
        group.entries.zip(headers).forEach { (event, header) ->
            val kind = if (event.flag("byid") && header.id !in answered) ObjectKind.Named else ObjectKind.Entry
            val answer = objects[header.id to kind]?.takeIf { it.isNotEmpty() }?.removeAt(0)?.answer?.traceName()
            val expected = event.string("r")
            if (answer != expected) out += "offered one at a time $expected, in the bundle $answer"
        }
        val takenNow = receiver.holdings.headers.keys - group.before.headers.keys
        if (out.isEmpty() && result.change.headers != takenNow) out += "the headers taken"
        return out
    }

    /**
     * The bundle of mailbox items judged by `give.takeItem`, with the removals the [entries]' items
     * named. The model has no rule for an item whose giver's `deviceAdd` the receiver did not hold
     * when it arrived: it takes it, where the format does not read it. Such a bundle
     * is judged as the model's, by `give.takeBundle`, and counted.
     */
    private fun ofItem(
        entries: List<JsonObject>,
        questions: MemoryGiveQuestions,
        giver: Id,
        bundle: ArrivedBundle,
        answered: Set<Id>,
    ): BundleTaken {
        val items = entries.mapNotNull { it.present("item")?.jsonPrimitive?.int }.distinct()
        val removals = items
            .map { itemRemovals[it] ?: fail("an item arrived that was not left") }
            .fold(emptyMap<Id, List<Id>>()) { all, one ->
                (all.keys + one.keys).associateWith { (all[it].orEmpty() + one[it].orEmpty()).distinct() }
            }
        val named = bundle.copy(removals = removals)
        if (items.any { itemRead[it] != true }) {
            tally.applied("bundle in a mailbox item the format does not read: as the model's, by give.takeBundle")
            return takeBundle(questions, giver, named, asked = answered)
        }
        return takeItem(questions, giver, named, asked = answered).taken.also { inItemByTakeItem = true }
    }

    /**
     * The rows of the hand-over: each entry offered as one, with the headers by id it names; a
     * header by id that no entry of it names is an answer to an ask, a row
     * of its own, and is among the ids given back as asked.
     */
    private fun bundleOf(
        entries: List<JsonObject>,
        headers: List<EntryHeader>,
    ): Pair<ArrivedBundle, Set<Id>> {
        val rows = entries.zip(headers).filter { !it.first.flag("byid") }
        val byId = entries.zip(headers).filter { it.first.flag("byid") }.map { it.second }
        val named = rows.associate { (_, header) -> header.id to closure(header, byId) }
        val answers = byId.filter { header -> named.values.none { header.id in it } }
        val placed = HashSet<Id>()
        val bundle = ArrivedBundle(
            entries = rows.map { (event, header) ->
                ArrivedEntry(
                    header = ArrivedHeader.Opened(header),
                    withPayload = event.flag("pay"),
                    named = byId
                        .filter { it.id in named.getValue(header.id) && placed.add(it.id) }
                        .map { ArrivedNamed(ArrivedHeader.Opened(it)) },
                )
            } + answers.map { ArrivedEntry(ArrivedHeader.Opened(it), withPayload = false) },
        )
        return bundle to answers.mapTo(HashSet()) { it.id }
    }

    /** What [entry] names among [byId], through `replaces`. */
    private fun closure(
        entry: EntryHeader,
        byId: List<EntryHeader>,
    ): Set<Id> {
        val lookup = byId.associateBy { it.id }
        val out = HashSet<Id>()
        val todo = entry.change.replaces.toMutableList()
        var next = 0
        while (next < todo.size) {
            val id = todo[next++]
            if (!out.add(id)) continue
            lookup[id]?.let { todo += it.change.replaces }
        }
        return out
    }
}

private fun IntakeAnswer.traceName(): String = when (this) {
    IntakeAnswer.Take -> "take"
    IntakeAnswer.Have -> "have"
    IntakeAnswer.Payload -> "payload"
    IntakeAnswer.Refetch -> "refetch"
    IntakeAnswer.Wait, IntakeAnswer.WaitsForRemovals -> "wait"
    IntakeAnswer.Refuse -> "refuse"
    IntakeAnswer.Outside -> "outside"
    IntakeAnswer.NoKey -> "nokey"
    IntakeAnswer.Stopped -> "stopped"
    IntakeAnswer.NotOwn -> "notown"
    IntakeAnswer.Deferred -> "deferred"
    IntakeAnswer.Copy -> "copy"
}
