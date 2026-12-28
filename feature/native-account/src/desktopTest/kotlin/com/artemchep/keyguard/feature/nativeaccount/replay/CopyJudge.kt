package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.keep.CopyReading
import com.artemchep.keyguard.feature.nativeaccount.keep.FixedCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.KeptCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.MergedCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.fixCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.lossBy
import com.artemchep.keyguard.feature.nativeaccount.keep.mergedCopy
import com.artemchep.keyguard.feature.nativeaccount.keep.readCopy
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldKey
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Judges the kept copies of one trace (events `copy` and `merge`).
 *
 * After every statement a device takes, [lossBy] says which collections it stops reading, and
 * [fixCopy] fixes a copy of each from what it holds then, told of the copies it fixed of that
 * collection before. Each copy read alone must give, on its collection's entries, the verdicts
 * the device gave when it fixed it. In a world the model runs with kept copies (the suite
 * `copies`, and every scripted history that has a `copy`), those copies must be the `copy`
 * events that follow, in their order, and each must hold what the event's copy holds and read as
 * it does ([readCopy]). Each `merge` is judged by [mergedCopy] of the copies it names, field by
 * field.
 *
 * The model fixes no copy for a device of the host: such a copy, which the Kotlin implementation has for a
 * device that was cut, is counted and not judged. In other worlds the copies fixed are counted.
 *
 * Each copy is fixed from maps the judge keeps and can change afterwards ([refreshLive]): a copy
 * must not follow them.
 *
 * @param judged the world is one the model runs with kept copies.
 * @param compare compare each copy and merge with the trace; without, they are only recorded,
 * for the laws ([KeptCopyLawsTest]) to judge by themselves.
 */
class CopyJudge(
    private val world: TraceWorld,
    private val tally: Tally,
    private val fail: (String) -> Nothing,
    private val judged: Boolean,
    private val compare: Boolean = true,
) {
    /** The copies fixed, by the index the trace gives them. */
    val copies = mutableListOf<FixedCopy>()

    /** What each copy of [copies] read when it was fixed. */
    val readAtFix = mutableListOf<CopyReading>()

    /** Each copy of [copies] as fixed with no earlier copy named: what it holds is the same. */
    val fixedAlone = mutableListOf<KeptCopy>()

    /** Each `merge`: the copies it names, whether one device fixed them all, and its reading. */
    val merges = mutableListOf<MergeRecord>()

    /** The merged fields that differ from the model for the one known reason, see [judgeField]. */
    var erasedAtFix = 0
        private set

    /** Every statement of the world, in the order it entered. */
    val statementsInOrder: List<Statement> get() = world.statements.values.toList()

    private val pending = ArrayDeque<Pending>()

    /** The payloads the model's copy holds, of each copy of [copies]. */
    private val modelPayloads = mutableListOf<Set<Id>>()

    /** Every copy the module fixed, by its device and collection, in order. */
    private val fixedBy = mutableMapOf<Pair<Id?, Id>, MutableList<KeptCopy>>()

    /** The maps each copy was fixed from, by the device that holds them. */
    private val live = mutableListOf<Pair<Int, LiveHoldings>>()

    /**
     * Device [handle] took [statement], from [before] to [after], with the state before and the
     * answers after: the copies it fixes now.
     */
    @Suppress("LongParameterList") // What a statement taken is, before and after.
    fun statementTaken(
        handle: Int,
        statement: Statement,
        before: Holdings,
        beforeState: AccountState,
        after: Holdings,
        answers: DeviceAnswers,
        offered: Boolean,
    ) {
        val held = LiveHoldings(after)
        val loss = lossBy(before, beforeState, statement.id, StatementsHeld.of(held.holdings)) ?: return
        live += handle to held
        for (collection in loss.collections.sorted()) {
            val earlier = fixedBy.getOrPut(after.device to collection) { mutableListOf() }
            val fixed = fixCopy(loss, collection, held.holdings, earlier.toList()) { emptySet() }
            val alone = fixCopy(loss, collection, after, emptyList()) { emptySet() }
            val reading = readCopy(fixed.copy)
            // The copy read alone answers, on its collection's entries, as the device did.
            val own = fixed.copy.headers.values
                .filter { fixed.copy.asHoldings().collectionOf(it) == collection }
                .mapTo(mutableSetOf()) { it.id }
            same(
                "copy of $collection: verdicts read alone",
                answers.headers.verdicts.filterKeys { it in own },
                reading.verdicts.filterKeys { it in own },
            )
            tally.judged("copy: read alone, its verdicts on its collection's entries are the device's when it fixed it")
            earlier += fixed.copy
            when {
                !judged -> tally.applied("copy: fixed by the module, in a world the model runs without kept copies")

                after.person == after.host ->
                    tally.applied("copy: a host's device's, which the model does not fix")

                !offered -> tally.applied("copy: fixed on a statement a script took outside a delivery")

                else -> pending.addLast(Pending(handle, fixed, reading, alone.copy))
            }
        }
    }

    /** Writes what each device holds now into the maps its copies were fixed from. */
    fun refreshLive() {
        live.forEach { (handle, held) -> held.refresh(world.device(handle).holdings) }
    }

    /** Before each event: a copy the module fixed must be met by the `copy` events after its statement. */
    fun before(kind: String) {
        if (kind == "copy" || kind == "erase" || pending.isEmpty()) return
        val left = pending.joinToString { "device ${it.handle}, ${it.fixed.copy.collection}" }
        fail("the module fixed copies the model did not: $left")
    }

    fun copy(event: JsonObject) {
        val next = pending.removeFirstOrNull() ?: fail("a copy the module did not fix")
        val fixed = next.fixed
        val copy = fixed.copy
        if (event.int("copy") != copies.size) fail("copies out of order")
        readAtFix += next.reading
        fixedAlone += next.alone
        copies += fixed
        val holdings = copy.asHoldings()
        val ofCollection = event.ids("hd").filter { id ->
            world.entries[id]?.let { holdings.collectionOf(it) } == copy.collection
        }
        modelPayloads += event.ids("pl").intersect(ofCollection.toSet())
        if (!compare) return
        if (event.int("d") != next.handle) fail("a copy of device ${event.int("d")}, fixed for ${next.handle}")
        if (event.id("c") != copy.collection) fail("a copy of ${event.id("c")}, fixed of ${copy.collection}")
        if (event.id("dev") != copy.device) fail("a copy by ${event.id("dev")}, fixed by ${copy.device}")
        same("st", event.ids("st"), copy.statements.keys)
        same("kept", event.ids("kept"), copy.keptBeside.keys)
        // The model's copy holds every header the device held; the Kotlin implementation's, those of the
        // collection and those of other chains its cut-offs name.
        val named = copy.statements.values.filterIsInstance<CarriesCutOffs>()
            .flatMap { it.cuts.values.flatten().flatten() }
            .toSet()
        same("hd", event.ids("hd").filter { it in ofCollection || it in named }.toSet(), copy.headers.keys)
        // The model keeps the payloads of an item deleted for good in the copy; the Kotlin implementation erases
        // them when the copy is fixed.
        same("pl", modelPayloads.last(), copy.payloads + fixed.erased.erased)
        if (fixed.erased.erased.isNotEmpty()) {
            tally.applied("copy: payloads of an item deleted for good, erased as it is fixed (Kotlin only)")
        }
        tally.judged("copy: fixCopy, as copies.Copy holds it")
        judgeRead(event.getValue("read").jsonObject, next.reading)
    }

    private fun judgeRead(
        read: JsonObject,
        reading: CopyReading,
    ) {
        same("read items", strings(read, "items"), reading.items.map { it.encode() }.toSet())
        same("read purges", read.ids("purges"), reading.purges)
        val cur = read["cur"]?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.content }
        same("read cur", cur, reading.current.entries.associate { it.key.encode() to it.value.toString() })
        val est = read["est"]?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.content.toInt() }
        same("read est", est, reading.verdicts.entries.associate { it.key.toString() to it.value.code() })
        tally.judged("copy: readCopy, as Copy.read")
    }

    fun merge(event: JsonObject) {
        val indices = event.intList("copies").orEmpty()
        indices.forEach { if (it !in copies.indices) fail("no copy $it") }
        val named = indices.map { copies[it].copy }
        if (!event.flag("one_device") || named.map { it.device to it.collection }.distinct().size != 1) {
            fail("a merge must name copies of one collection on one device")
        }
        val merged = mergedCopy(named)
        merges += MergeRecord(named, merged)
        if (!compare) return
        val expected = event.getValue("merged").jsonObject
        same("merged items", strings(expected, "items"), merged.items.keys.map { it.encode() }.toSet())
        same("merged kept", expected.ids("kept"), merged.keptBeside)
        val show = expected["show"]?.jsonObject.orEmpty()
        val fields = merged.items.flatMap { (item, answer) -> answer.fields.keys.map { FieldKey(item, it) } }
        val device = oneDevice(named, statementsInOrder)
        val deviceAnswers = DeviceAnswers.of(device)
        for (key in fields.sortedBy { it.encode() }) {
            val field = show[key.encode()]?.jsonObject
            if (field == null) {
                judgeOnlyDesign(merged, key, device, deviceAnswers)
            } else {
                judgeField(merged, key, field, indices)
                judgeBeside(merged, key, device, deviceAnswers, indices)
            }
        }
        val missing = show.keys - fields.map { it.encode() }.toSet()
        if (missing.isNotEmpty()) fail("merged fields the module does not show: ${missing.sorted()}")
        tally.judged("merge: mergedCopy, one device's copies")
    }

    /**
     * A field the model does not show: one whose only entries are the person's own that a
     * removal made void, or that the merged copy cannot tell, which the Kotlin implementation shows with the
     * item. Each is compared with the verdicts of one device that holds every copy ([device],
     * [answers]).
     */
    private fun judgeOnlyDesign(
        merged: MergedCopy,
        key: FieldKey,
        device: Holdings,
        answers: DeviceAnswers,
    ) {
        val where = "merged field ${key.encode()}, which the model does not show"
        val answer = merged.items.getValue(key.item).fields.getValue(key.path)
        val beside = merged.beside.getValue(key)
        val nothingElse = answer.field.winner == null && answer.field.alsoThere.isEmpty() &&
            answer.shown == Shown.Absent && beside.withItem.isEmpty() && beside.seen.isEmpty()
        if (!nothingElse) fail("$where: the module shows more than entries left out or it cannot tell")
        judgeBeside(merged, key, device, answers, emptyList())
        if (beside.ownLeftOut.isEmpty() && beside.cannotTell.isEmpty()) fail("$where: an empty field")
        tally.judged("merge field the model does not show: own entries left out, entries it cannot tell")
    }

    /**
     * What shows with a merged field beside its value, which the trace does not write: the
     * person's own entries that a removal made void, and the entries it cannot tell, by the
     * verdicts of one device that holds every copy ([device], [answers]); none that was current
     * in one of the copies [indices] (their readings, judged against the trace's), and no own
     * entry that the value shown has seen.
     */
    private fun judgeBeside(
        merged: MergedCopy,
        key: FieldKey,
        device: Holdings,
        answers: DeviceAnswers,
        indices: List<Int>,
    ) {
        val where = "merged field ${key.encode()}"
        val answer = merged.items.getValue(key.item).fields.getValue(key.path)
        val beside = merged.beside.getValue(key)
        val was = indices.mapNotNullTo(mutableSetOf()) { readAtFix[it].current[key] }
        val winner = answer.field.winner
        val hides = answer.shown is Shown.Value || answer.shown is Shown.Deleted
        val hidden = winner?.takeIf { hides }?.let { answers.fields.items[key.item]?.seenBy(it) }.orEmpty()
        val ofField = device.headers.values.filter { header ->
            header.change.item == key.item.item && key.path in header.change.fields &&
                device.collectionOf(header) == key.item.collection
        }
        val own = ofField.filter { header ->
            answers.headers.verdicts[header.id] == EntryVerdict.Void && header.id !in answers.headers.failing &&
                device.statement(header.device)?.by == device.person
        }
        val cannotTell = ofField.filter { answers.headers.verdicts[it.id] == EntryVerdict.CannotTell }
        same("$where: own entries left out", own.ids() - was - hidden, beside.ownLeftOut)
        same("$where: entries it cannot tell", cannotTell.ids() - was, beside.cannotTell)
    }

    private fun judgeField(
        merged: MergedCopy,
        key: FieldKey,
        field: JsonObject,
        indices: List<Int>,
    ) {
        val answer = merged.items.getValue(key.item).fields.getValue(key.path)
        val beside = merged.beside.getValue(key)
        val where = "merged field ${key.encode()}"
        if (field.idOrNull("now") != answer.field.winner) {
            fail("$where: now ${answer.field.winner}, expected ${field["now"]}")
        }
        same("$where also", field.ids("also"), answer.field.alsoThere)
        if (isErasedAtFix(answer.shown, field, indices)) {
            // The model keeps the winner's payload in a copy whose item a `purge` deleted; the
            // Kotlin implementation erased it when that copy was fixed, and no copy of this merge holds it, so
            // the field is not received, and nothing hides behind it: what the model has seen
            // shows with the item.
            same("$where with", field.ids("with") + field.ids("seen"), beside.withItem)
            same("$where seen", emptySet(), beside.seen)
            erasedAtFix += 1
            tally.judged(
                "merge field: now, also, with, seen; not received where the copies of the merge erased it at fix",
            )
            return
        }
        same("$where what", setOf(field.string("what")), setOf(answer.shown.what()))
        same("$where with", field.ids("with"), beside.withItem)
        same("$where seen", field.ids("seen"), beside.seen)
        tally.judged("merge field: now, also, with, what, seen")
        if (beside.ownLeftOut.isNotEmpty()) tally.applied("merge field: the person's own entries left out, also there")
        if (beside.cannotTell.isNotEmpty()) tally.applied("merge field: entries it cannot tell, with the item")
    }

    /**
     * The model shows the value of the entry that wins, and the module does not, for one reason
     * alone: some copy of this merge holds its payload in the model, a copy of this merge erased
     * it when it was fixed, and none of them holds it in the module.
     */
    private fun isErasedAtFix(
        shown: Shown,
        field: JsonObject,
        indices: List<Int>,
    ): Boolean {
        if (shown !is Shown.NotReceived || field.string("what") != "value") return false
        val entry = shown.entry
        return indices.any { entry in modelPayloads[it] } &&
            indices.any { entry in copies[it].erased.erased } &&
            indices.none { entry in copies[it].copy.payloads }
    }

    private fun <T> same(
        what: String,
        expected: T,
        computed: T,
    ) {
        if (expected != computed) fail("$what: computed $computed, expected $expected")
    }

    private class Pending(
        val handle: Int,
        val fixed: FixedCopy,
        val reading: CopyReading,
        val alone: KeptCopy,
    )
}

/** A `merge` of a trace: the copies it names, in its order, and the module's reading of them. */
class MergeRecord(
    val copies: List<KeptCopy>,
    val merged: MergedCopy,
)

/**
 * Holdings whose maps the judge keeps and can change afterwards, as an app's store could hand
 * them: what a device holds, in maps of its own.
 */
private class LiveHoldings(of: Holdings) {
    private val statements = LinkedHashMap(of.statements)
    private val keptBeside = LinkedHashMap(of.keptBeside)
    private val headers = LinkedHashMap(of.headers)
    private val payloads = LinkedHashSet(of.payloads)

    val holdings = of.copy(statements = statements, keptBeside = keptBeside, headers = headers, payloads = payloads)

    fun refresh(now: Holdings) {
        statements.clear()
        statements.putAll(now.statements)
        keptBeside.clear()
        keptBeside.putAll(now.keptBeside)
        headers.clear()
        headers.putAll(now.headers)
        payloads.clear()
        payloads.addAll(now.payloads)
    }
}

/**
 * A device of the copies' person that took, in the order they entered the world, every
 * statement of the copies but the `purge` statements, and holds every header and payload of
 * them (the model's `CopyRun.one_device`).
 */
fun oneDevice(
    copies: List<KeptCopy>,
    world: List<Statement>,
): Holdings {
    val first = copies.first()
    val held = copies.flatMap { it.statements.keys + it.keptBeside.keys }.toSet()
    val empty = first.asHoldings().copy(
        statements = emptyMap(),
        keptBeside = emptyMap(),
        headers = copies.flatMap { it.headers.values }.associateBy { it.id },
        payloads = copies.flatMap { it.payloads }.toSet(),
    )
    return world
        .filter { it.id in held && it !is Purge }
        .fold(empty) { holdings, statement -> takeStatement(holdings, statement).holdings }
}

private fun strings(
    json: JsonObject,
    key: String,
): Set<String> = json[key]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()

private fun List<EntryHeader>.ids(): Set<Id> = mapTo(mutableSetOf()) { it.id }

private fun Shown.what(): String = when (this) {
    Shown.Absent -> "absent"
    is Shown.Deleted -> "deleted"
    is Shown.Value -> "value"
    is Shown.NotReceived -> "not received"
}

private fun JsonObject?.orEmpty(): JsonObject = this ?: JsonObject(emptyMap())
