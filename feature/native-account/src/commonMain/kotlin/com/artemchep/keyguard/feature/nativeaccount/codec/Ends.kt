@file:Suppress("ReturnCount") // A reader stops at the first row it cannot read: the message is malformed then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id

// Both the Ends message and `ends` in a bundle use this encoding.
//
//     1 statements: [[person, [id], count, digest]]   the statements of that person that none of
//                                                     theirs names in `prev`; how many of that
//                                                     person's statements the device holds; and
//                                                     H("person-statements", their ids, sorted, joined)
//     2 chains:     [[dev, auth, [id]]]               the counting ends of that chain and the entries a cut-off names
//
//     digest = H("ends", the encoding of [statements, chains])
//
// in one order: persons by id, chains by `dev` and then `auth`, the ids of each row sorted,
// nothing twice, and an empty list where a side has none.

internal const val ENDS_STATEMENTS = 1
internal const val ENDS_CHAINS = 2

private const val STATEMENT_ROW = 4
private const val CHAIN_ROW = 3

/** Chains in canonical order, by `dev`, then by `auth`. */
private val CHAIN_ORDER: Comparator<ChainId> = compareBy<ChainId> { it.device }.thenBy { it.auth }

/**
 * What a device holds of one person's statements, the row of that person in ends. The
 * statements it holds are those it took and keeps: none that waits, none it found void or
 * refused, and no void `deviceAdd` kept beside a header.
 *
 * @property tips the ids of their statements that none of theirs names in `prev`: sorted, each once.
 * @property count how many of their statements the device holds, [tips] among them.
 * @property digest `H("person-statements", the ids of those statements, sorted, joined)`, 32 bytes.
 * Two rows with the same [tips] differ here where one device lacks a statement behind them.
 */
data class StatementRow(
    val tips: List<Id>,
    val count: ULong,
    val digest: PublicBytes,
) {
    init {
        require(digest.size == ID_SIZE) { "A person's digest is $ID_SIZE bytes." }
    }

    /**
     * `true` where this row and [other] may be two parts of one row: one count and one digest,
     * and their tips joined no more than that count.
     */
    fun joinsWith(other: StatementRow): Boolean =
        count == other.count && digest == other.digest && (tips + other.tips).distinct().size.toULong() <= count

    companion object {
        /**
         * The row of a device that holds [held] of one person's statements, by id, of which [tips]
         * are those none of them names in `prev`: its digest made by [primitives].
         */
        fun of(
            tips: Collection<Id>,
            held: Collection<Id>,
            primitives: Primitives,
        ): StatementRow {
            val ids = held.distinct().sorted()
            val digest = PublicBytes(primitives.hash(Labels.PERSON_STATEMENTS, joined(ids)))
            return StatementRow(tips.distinct().sorted(), ids.size.toULong(), digest)
        }
    }
}

/**
 * What a device holds of an account, toward one peer: for each person, a
 * [StatementRow]: the ids of their statements that none of theirs names in `prev`, how many it
 * holds and their digest; for each chain, its counting ends and the entries a cut-off names. A
 * typed value in the one order of the format: persons and chains sorted, each row's ids sorted
 * and each once, and no row without ids, which the format leaves out.
 *
 * @property statements by person.
 * @property chains by chain.
 */
class Ends private constructor(
    val statements: Map<Id, StatementRow>,
    val chains: Map<ChainId, List<Id>>,
) {
    /** `true` where it names nothing: such ends are left out of a bundle. */
    val isEmpty: Boolean get() = statements.isEmpty() && chains.isEmpty()

    /**
     * `true` where these ends and [other] may be two parts of one device's ends: each person in
     * both has the same count and digest in each, and no more tips in the two than that count
     * ([StatementRow.joinsWith]). A session refuses parts that do not.
     */
    fun joinsWith(other: Ends): Boolean = statements.all { (person, row) ->
        other.statements[person]?.let(row::joinsWith) ?: true
    }

    /**
     * These ends and [other] joined: the rows of each field, and the ids of a row that is in
     * both, a person's with the count and digest both have. Only ends that join ([joinsWith]):
     * a session refuses parts that do not before it joins them.
     */
    operator fun plus(other: Ends): Ends {
        require(joinsWith(other)) { "A person's row differs in its count or digest, or holds more ids than it." }
        return join(other)
    }

    private fun join(other: Ends): Ends = of(
        statements = (statements.keys + other.statements.keys).associateWith {
            val mine = statements[it]
            val theirs = other.statements[it]
            when {
                mine == null -> checkNotNull(theirs)
                theirs == null -> mine
                else -> mine.copy(tips = mine.tips + theirs.tips)
            }
        },
        chains = (chains.keys + other.chains.keys).associateWith {
            chains[it].orEmpty() + other.chains[it].orEmpty()
        },
    )

    /** `H("ends", the encoding of [statements, chains])`, in the one order. */
    fun digest(primitives: Primitives): PublicBytes =
        PublicBytes(primitives.hash(Labels.ENDS, encodeCbor(CborList(listOf(statementRows(), chainRows())))))

    internal fun statementRows(): CborList = CborList(
        statements.map { (person, row) ->
            CborList(listOf(person.cbor(), cborIds(row.tips), CborUInt(row.count), row.digest.cbor()))
        },
    )

    internal fun chainRows(): CborList = CborList(
        chains.map { (chain, ids) -> CborList(listOf(chain.device.cbor(), chain.auth.cbor(), cborIds(ids))) },
    )

    override fun equals(other: Any?): Boolean =
        other is Ends && statements == other.statements && chains == other.chains

    override fun hashCode(): Int = 31 * statements.hashCode() + chains.hashCode()

    override fun toString(): String = "Ends(${statements.size} persons, ${chains.size} chains)"

    companion object {
        /** No ends. */
        val None: Ends = Ends(emptyMap(), emptyMap())

        /**
         * Ends of these rows, put in the one order of the format: sorted, each id once, no row
         * without ids. A person's count and digest are as given.
         */
        fun of(
            statements: Map<Id, StatementRow>,
            chains: Map<ChainId, Collection<Id>>,
        ): Ends = Ends(
            statements = statements
                .filterValues { it.tips.isNotEmpty() }
                .entries
                .sortedBy { it.key }
                .associate { (person, row) -> person to row.copy(tips = row.tips.distinct().sorted()) },
            chains = chains
                .filterValues { it.isNotEmpty() }
                .entries
                .sortedWith(compareBy(CHAIN_ORDER) { it.key })
                .associate { (chain, ids) -> chain to ids.distinct().sorted() },
        )
    }
}

/**
 * The ends in [fields], at [statementsKey] and [chainsKey]: rows of `[person, [id], count,
 * digest]` and `[dev, auth, [id]]`. A row with another number of elements, an id or a digest
 * that is not 32 bytes, a row with no id, or a count below the ids of its row, is malformed: the
 * format leaves an empty list out, a row with no id names nothing, and a device holds each end
 * it names. A row met twice is joined, as rows of two parts are, and one person's rows that
 * differ in their count or digest are malformed.
 */
internal fun Findings.readEnds(
    fields: Fields,
    name: String,
    statementsKey: Int = ENDS_STATEMENTS,
    chainsKey: Int = ENDS_CHAINS,
): Ends? {
    // The rows of one person or one chain are gathered in one set and put in order once, by
    // [Ends.of]: repeated rows cost what they hold, not the list so far again for each.
    val statements = LinkedHashMap<Id, StatementRow>()
    val tips = LinkedHashMap<Id, LinkedHashSet<Id>>()
    fields.list(statementsKey).forEach { item ->
        val (person, row) = statementRow(item, name) ?: return null
        val before = statements.getOrPut(person) { row.copy(tips = emptyList()) }
        if (before.count != row.count || before.digest != row.digest) {
            return malformed("$name: a person's rows differ")
        }
        val all = tips.getOrPut(person) { LinkedHashSet() }
        all += row.tips
        if (all.size.toULong() > row.count) return malformed("$name: a person's count is below their ids")
    }
    val chains = LinkedHashMap<ChainId, LinkedHashSet<Id>>()
    fields.list(chainsKey).forEach { row ->
        val items = row(row, CHAIN_ROW, "$name: a row of chains") ?: return null
        val chain = ChainId(
            device = id(items[0], "$name: a chain's dev") ?: return null,
            auth = id(items[1], "$name: a chain's auth") ?: return null,
        )
        val ids = ids(items[2], "$name: a row's ids") ?: return null
        chains.getOrPut(chain) { LinkedHashSet() } += ids
    }
    return Ends.of(statements.mapValues { (person, row) -> row.copy(tips = tips.getValue(person).toList()) }, chains)
}

/** [item] as a person and their row, `[person, [id], count, digest]`, its ids as they came. */
private fun Findings.statementRow(
    item: CborItem,
    name: String,
): Pair<Id, StatementRow>? {
    val items = row(item, STATEMENT_ROW, "$name: a row of statements") ?: return null
    val person = id(items[0], "$name: a person") ?: return null
    val ids = ids(items[1], "$name: a row's ids") ?: return null
    val count = uint(items[2], "$name: a person's count") ?: return null
    val digest = bytes(items[3], ID_SIZE, "$name: a person's digest") ?: return null
    return person to StatementRow(ids, count, PublicBytes(digest))
}

/** [item] as a list of exactly [size] elements. */
internal fun Findings.row(
    item: CborItem,
    size: Int,
    name: String,
): List<CborItem>? {
    val items = (item as? CborList)?.items ?: return malformed("$name is not a list")
    return if (items.size == size) items else malformed("$name is not $size elements")
}

/** [item] as an id of 32 bytes. */
internal fun Findings.id(
    item: CborItem,
    name: String,
): Id? = bytes(item, ID_SIZE, name)?.let(Id::of)

/** [item] as a list of ids that is not empty. */
internal fun Findings.ids(
    item: CborItem,
    name: String,
): List<Id>? {
    val items = (item as? CborList)?.items ?: return malformed("$name is not a list")
    if (items.isEmpty()) return malformed("$name is an empty list")
    return items.map { id(it, name) ?: return null }
}
