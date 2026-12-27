package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState

/** TEST ONLY: the parts of a hand-over a test compares. */
fun HandOver.parts(): Map<String, Any?> = mapOf(
    "basis" to basis,
    "host" to host,
    "statements" to statements,
    "entries" to entries,
    "payloads" to payloads,
    "asks" to asks,
    "writers" to writers,
    "removals" to removals,
    "lacking" to lacking,
    "names" to names,
    "boxes" to boxes,
    "giveIcon" to giveIcon,
    "peerShowsMore" to peerShowsMore,
)

/** TEST ONLY: the bytes of what [questions] hold, each object's bytes its id. */
fun idBytes(questions: GiveQuestions): ObjectBytes = object : ObjectBytes {
    private val held = questions.statements().asHoldings

    override fun statement(id: Id): PublicBytes? = PublicBytes(id.toByteArray()).takeIf { held.holdsStatement(id) }

    override fun header(id: Id): PublicBytes? = PublicBytes(id.toByteArray()).takeIf { questions.header(id) != null }

    override fun payload(id: Id): PublicBytes? =
        PublicBytes(id.toByteArray()).takeIf { questions.payload(id) == PayloadState.Held }
}

/**
 * TEST ONLY: every slice of [plan], each of [limit] planned rows, the first with [peerAsks]; and
 * the slices put together again: the statements and the rows one after the other, then the
 * answers, which the first slice holds. Each slice's bundles are checked by [checkSliceRemovals]
 * over [bytes], whose bytes are each object's id.
 */
fun assembleSlices(
    plan: HandOverPlan,
    questions: GiveQuestions,
    limit: Int,
    peerAsks: List<Ask>,
    peerHas: PeerHas? = null,
    bytes: ObjectBytes = idBytes(questions),
): Pair<HandOver, List<HandOver>> {
    val slices = mutableListOf<HandOver>()
    while (plan.hasMore) {
        slices += plan.slice(questions, limit, if (slices.isEmpty()) peerAsks else emptyList(), peerHas)
    }
    checkSliceRemovals(slices, questions, plan.known, bytes)
    val rows = slices.flatMap { slice -> slice.entries.filter { it.entry in plan.rows } }
    val answers = slices.flatMap { slice -> slice.entries.filter { it.entry !in plan.rows } }
    val first = slices.first()
    check(slices.drop(1).none { it.giveIcon })
    val whole = HandOver(
        basis = first.basis,
        host = first.host,
        statements = slices.flatMap { it.statements },
        entries = rows + answers,
        payloads = slices.flatMap { it.payloads },
        asks = first.asks,
        writers = slices.fold(emptyMap()) { all, slice -> all + slice.writers },
        removals = slices.fold(emptyMap()) { all, slice -> all + slice.removals },
        lacking = first.lacking,
        names = first.names,
        boxes = first.boxes,
        giveIcon = first.giveIcon,
        peerShowsMore = first.peerShowsMore,
    )
    return whole to slices
}

/**
 * TEST ONLY: checks each bundle of [slices], the slices of one hand-over in their order, as
 * [toBundles] makes them over [bytes] (each object's bytes its id):
 *
 * - a bundle that holds entries, headers or payloads names exactly the removals the taking rule asks
 *   for of its own objects: each removal that shuts someone out that the giver holds, of the
 *   host and of the person whose device wrote each of them;
 * - each removal a bundle names is carried as a statement in it or in an earlier bundle of the
 *   hand-over, or the peer's [peerEnds] show it, or the peer handed it ([peerHanded]), or the
 *   test knows the peer holds it ([peerHolds]): a removal behind a tip, which a proof spares.
 */
fun checkSliceRemovals(
    slices: List<HandOver>,
    giver: GiveQuestions,
    peerEnds: Ends?,
    bytes: ObjectBytes,
    peerHanded: Set<Id> = emptySet(),
    peerHolds: Set<Id> = emptySet(),
) {
    val held = giver.statements().asHoldings
    val carried = HashSet<Id>()
    val bySigner = held.statements.values.filter { it.isRemovalThatShuts() }
        .groupBy({ it.by }, { it.id })
        .mapValues { (_, ids) -> ids.sorted() }
    // Equal signer rows also cover removals behind a tip. Equal tips alone do not.
    val shown = peerEnds?.statements?.flatMapTo(HashSet()) { (signer, row) ->
        if (row == giver.giverState().statementRows[signer]) bySigner[signer].orEmpty() else row.tips
    }.orEmpty()
    slices.flatMap { it.toBundles(bytes) }.forEachIndexed { index, bundle ->
        bundle.statements.mapTo(carried) { Id.of(it.toByteArray()) }
        val objects = bundle.entries.flatMap { row ->
            listOf(Id.of(row.header.toByteArray())) + row.named.map { Id.of(it.header.toByteArray()) }
        } + bundle.payloads.map { Id.of(it.toByteArray()) }
        val signers = objects.mapNotNullTo(HashSet()) { id ->
            giver.header(id)?.header?.device?.let { held.statement(it)?.by }
        }
        if (objects.isNotEmpty()) signers += held.host
        val expected = signers.sorted().mapNotNull { signer -> bySigner[signer]?.let { signer to it } }
        check(expected == bundle.removals.toList()) {
            "Bundle $index expected removals $expected, got ${bundle.removals}."
        }
        bundle.removals.values.flatten().forEach { removal ->
            check(removal in carried || removal in shown || removal in peerHanded || removal in peerHolds) {
                "Bundle $index names the removal $removal, which neither it nor a bundle before carries."
            }
        }
    }
}
