package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.StatementRow
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Statement

// Statement requests use `asks` of kind 3. What a device knows it lacks of the statement kind,
// and whom it asks for it. The app keeps how often it asks; nothing here keeps anything
// between calls.

/**
 * The most statement asks one bundle of a session carries, and one mailbox item (the app's
 * choice): beside a session's asks for headers and payloads.
 */
const val STATEMENT_ASKS_LIMIT: Int = 256

/**
 * A statement the device keeps waiting, in its inbox: its
 * [id], and its [signer] where this build reads it; null where it does not.
 */
data class WaitingStatement(
    val id: Id,
    val signer: Id?,
)

/**
 * What the device of [giverState] knows it lacks of the statement kind and asks its peers for,
 * by id, under the signer whose row in a peer's ends tells whether that peer can help
 * ([statementAsksToward]). Each list by id; a signer with none is left out.
 *
 * - Each id that a statement it holds names in `prev` ([GiverState.namedNotHeld]): under that
 *   statement's signer.
 * - The `personAdd` of the signer of each statement of [waiting] that reads: such a statement
 *   waits for it. Its id is that person's; under the host, who signs it.
 * - None it has in any way: held, kept beside a header, found void, or in [waiting], whether or
 *   not this build reads it, since an ask would bring the same bytes. The `prev` of a statement
 *   that waits is not read.
 * - None of [notAsked]: what the app keeps of those refused for good, and of those that wait in
 *   a mailbox item it left on the relay.
 */
fun lackingStatementIds(
    giverState: GiverState,
    waiting: Collection<WaitingStatement> = emptyList(),
    notAsked: Set<Id> = emptySet(),
): Map<Id, List<Id>> {
    val held = giverState.statements
    val waits = waiting.mapTo(HashSet()) { it.id }
    fun missing(id: Id) = !held.knowsStatement(id) && id !in notAsked && id !in waits
    val out = HashMap<Id, MutableSet<Id>>()
    giverState.namedNotHeld.forEach { (signer, ids) ->
        val asked = ids.filter { it !in waits && it !in notAsked }
        if (asked.isNotEmpty()) out.getOrPut(signer) { HashSet() } += asked
    }
    val host = held.account.host
    for (link in cutLinks(held.statements.values)) {
        if (missing(link)) out.getOrPut(host) { HashSet() } += link
    }
    waiting.mapNotNull { it.signer }
        .filter(::missing)
        .forEach { person -> out.getOrPut(host) { HashSet() } += person }
    return out.mapValues { (_, ids) -> ids.sorted() }
}

/**
 * Of [lacking] ([lackingStatementIds]), the ids this device asks one peer for, in the order it
 * asks: the host's first, then by signer, then by id. Only those of a signer whose row in
 * [peerRows], the peer's ends as it last showed them, differs from this device's in [myRows],
 * its tips, count or digest, or is not there: a peer whose row of a signer is this device's
 * holds the same statements of theirs, and cannot help. All of them where [peerRows] is null:
 * the peer's ends are not known.
 */
fun statementAsksToward(
    lacking: Map<Id, List<Id>>,
    host: Id,
    myRows: Map<Id, StatementRow>,
    peerRows: Map<Id, StatementRow>?,
): List<Id> = lacking.entries
    .filter { (signer, _) -> peerRows == null || peerRows[signer] == null || peerRows[signer] != myRows[signer] }
    .sortedWith(compareBy<Map.Entry<Id, List<Id>>> { it.key != host }.thenBy { it.key })
    .flatMap { it.value }
    .distinct()

/**
 * The statement asks a hand-over makes of one peer: [lacking], every id this device would ask
 * that peer for now ([statementAsksToward]), which stay open in a session while it lacks them;
 * and [due], those of them the app lets it ask now, in the order it asks. A session sends [due] a
 * page at a time.
 */
class StatementAsks(
    val lacking: List<Id>,
    val due: List<Id>,
) {
    override fun toString(): String = "StatementAsks(${lacking.size} lacking, ${due.size} due)"

    companion object {
        /** No statement asked for. */
        val None = StatementAsks(emptyList(), emptyList())
    }
}

private fun cutLinks(statements: Collection<Statement>): Set<Id> = buildSet {
    // Required links survive even if advisory prev tips were omitted.
    for (statement in statements) {
        val link = when (statement) {
            is CarriesCutOffs -> statement.pages?.tail
            is CutPage -> statement.previous
            else -> null
        } ?: continue
        add(link)
    }
}
