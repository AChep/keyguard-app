package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.feature.home.vault.search.filter.FilterHolder
import com.artemchep.keyguard.feature.send.search.filter.FilterSendHolder
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GroupedFiltersTest {
    private val context = testCipherFilterContext()

    @Test
    fun togglingOverlappingGroupsKeepsUnrelatedChoicesAndSections() {
        fun <T> checkGroups(choice: (String) -> T) {
            val a = choice("a")
            val b = choice("b")
            val c = choice("c")
            val other = mapOf("other" to setOf(b))
            val cases = listOf(
                Triple(emptySet(), setOf(a, b), setOf(a, b)),
                Triple(setOf(b), setOf(a, b), setOf(b, a)),
                Triple(setOf(a, b), setOf(b, c), setOf(a, b, c)),
                Triple(setOf(a, b, c), setOf(a, b), setOf(c)),
                Triple(setOf(a, b), setOf(a, b), emptySet()),
                Triple(setOf(c), emptySet(), setOf(c)),
            )
            cases.forEach { (before, group, expected) ->
                val state = other + ("selected" to before)
                val result = state.toggleFilterGroup("selected", group)
                assertEquals(other + ("selected" to expected), result, "before=$before, group=$group")
                assertEquals(expected.toList(), result.getValue("selected").toList())
                assertEquals(before, state.getValue("selected"))
            }
            assertEquals(other + ("new" to emptySet()), other.toggleFilterGroup("new", emptySet()))
        }
        checkGroups { DFilter.ById(it, DFilter.ById.What.FOLDER) }
        checkGroups { DSendFilter.ById(it, DSendFilter.ById.What.ACCOUNT) }
    }

    @Test
    fun vaultAndBothAgentsMatchAnyChoiceInEveryNonEmptySection() = runTest {
        val ciphers = listOf(
            createSecret("1", accountId = "a", type = DSecret.Type.Login),
            createSecret("2", accountId = "b", type = DSecret.Type.Login),
            createSecret("3", accountId = "c", type = DSecret.Type.Login),
            createSecret("4", accountId = "a", type = DSecret.Type.Card),
        )
        val accounts = setOf("a", "b").map { DFilter.ById(it, DFilter.ById.What.ACCOUNT) }.toSet()
        val selections = mapOf("account" to accounts, "type" to setOf(DFilter.ByType(DSecret.Type.Login)))
        val empty = mapOf("empty" to emptySet<DFilter.Primitive>())
        val cases = listOf(
            emptyMap<String, Set<DFilter.Primitive>>() to ciphers,
            empty to ciphers,
            selections to ciphers.take(2),
            selections + empty to ciphers.take(2),
        )
        cases.forEach { (state, expected) ->
            val holder = FilterHolder(state)
            assertSame(if (state.isEmpty()) null else holder.filter, holder.activeFilter)
            assertEquals(state.values.map { DFilter.Or(it) }, holder.filter.filters)
            assertEquals(expected, holder.filter.filterCiphers(context, ciphers), state.toString())
            val normalized = state.filterValues { it.isNotEmpty() }
            assertEquals(normalized, SshAgentFilter(state).normalize().state)
            assertEquals(normalized, GpgAgentFilter(state).normalize().state)
            listOf(SshAgentFilter(state), GpgAgentFilter(state)).forEach { agent ->
                assertEquals(normalized.isNotEmpty(), agent.isActive)
                assertEquals(FilterHolder(normalized).filter, agent.toDFilter())
                assertEquals(expected, agent.filterCiphers(context, ciphers), agent.toString())
            }
        }
    }

    @Test
    fun sendCombinesSectionsAndRetainsEmptyGroupsAndWrappedRows() = runTest {
        val rows = listOf(
            createSend("1", accountId = "a"),
            createSend("2", accountId = "b"),
            createSend("3", accountId = "c"),
            createSend("4", accountId = "a", type = DSend.Type.File),
        ).withIndex().toList()
        val accounts = setOf("a", "b").map { DSendFilter.ById(it, DSendFilter.ById.What.ACCOUNT) }.toSet()
        val selections = mapOf("account" to accounts, "type" to setOf(DSendFilter.ByType(DSend.Type.Text)))
        val empty = mapOf("empty" to emptySet<DSendFilter.Primitive>())
        val cases = listOf(
            emptyMap<String, Set<DSendFilter.Primitive>>() to rows,
            empty to rows,
            selections to rows.take(2),
            selections + empty to rows.take(2),
        )
        cases.forEach { (state, expected) ->
            val holder = FilterSendHolder(state)
            assertSame(if (state.isEmpty()) null else holder.filter, holder.activeFilter)
            assertEquals(state.values.map { DSendFilter.Or(it) }, holder.filter.filters)
            val actual = holder.activeFilter.filterSends(rows) { it.value }
            assertEquals(expected, actual, state.toString())
            expected.forEachIndexed { index, row -> assertSame(row, actual[index]) }
        }
    }

    @Test
    fun predicatesShortCircuitAndEmptySectionsImposeNoRestriction() {
        val empty = emptyList<(Int) -> Boolean>()
        val unreachable: (Int) -> Boolean = { error("unnecessary predicate") }
        val positive: (Int) -> Boolean = { it > 0 }
        assertTrue(empty.orPredicate()(0))
        assertTrue(empty.andPredicate()(0))
        assertTrue(listOf(positive, unreachable).orPredicate()(1))
        assertFalse(listOf(positive, unreachable).andPredicate()(0))
    }

    @Test
    fun inactiveFiltersSkipProjectionAndActiveOnesPrepareForEachList() = runTest {
        val login = DSecret.Login(password = "shared")
        val rows = listOf(
            createSecret("first", login = login),
            createSecret("unique", login = DSecret.Login(password = "unique")),
            createSecret("last", login = login),
        ).withIndex().toList()
        val inactive = FilterHolder(emptyMap()).activeFilter
        assertNull(inactive)
        assertSame(rows, inactive.filterCiphers(context, rows) { error("inactive") })
        assertSame(rows, FilterSendHolder(emptyMap()).activeFilter.filterSends(rows) { error("inactive") })
        val empty = mapOf("empty" to emptySet<DFilter.Primitive>())
        listOf(SshAgentFilter(empty), GpgAgentFilter(empty)).forEach { agent ->
            assertSame(rows, agent.filterCiphers(context, rows) { error("inactive") })
        }

        val filter = DFilter.ByPasswordDuplicates
        val actual = filter.filterCiphers(context, rows) { it.value }
        assertEquals(2, actual.size)
        assertSame(rows.first(), actual.first())
        assertSame(rows.last(), actual.last())
        assertEquals(emptyList(), filter.filterCiphers(context, rows.take(2)) { it.value })
    }

    @Test
    fun serializedSectionsAndRevisionKeepTheirOriginalShape() {
        val blob = """{"state":{"account":[{"type":"by_id","id":"a","what":"account"}],"empty":[]}}"""
        val holder = Json.decodeFromString<FilterHolder>(blob)
        assertEquals("a|ACCOUNT".hashCode(), holder.id)
        assertEquals(blob, Json.encodeToString(holder))
        assertEquals(blob, Json.encodeToString(Json.decodeFromString<SshAgentFilter>(blob)))
        assertEquals(blob, Json.encodeToString(Json.decodeFromString<GpgAgentFilter>(blob)))
        val send = Json.decodeFromString<FilterSendHolder>(blob)
        assertEquals(holder.id, send.id)
        assertEquals(blob, Json.encodeToString(send))
    }
}
