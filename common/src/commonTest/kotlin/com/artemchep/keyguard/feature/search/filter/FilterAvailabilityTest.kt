package com.artemchep.keyguard.feature.search.filter

import com.artemchep.keyguard.common.model.DFilterCipherPresence
import com.artemchep.keyguard.common.model.DSendFilter
import com.artemchep.keyguard.common.model.DSendFilterPresence
import com.artemchep.keyguard.common.model.existsIn
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilterAvailabilityTest {
    @Test
    fun availableValuesMatchPresenceIncludingMissingAttributes() = runTest {
        val tagged = createSecret(
            id = "a",
            tags = listOf("x", "y"),
            organizationId = "o",
            collectionIds = setOf("1", "2"),
        )
        val untagged = createSecret("b", folderId = "f")
        for (items in listOf(emptyList(), listOf(tagged), listOf(untagged), listOf(tagged, untagged))) {
            val presence = DFilterCipherPresence.of(items) { it }
            val source = flowOf(items, items.reversed())
            assertEquals(listOf(presence.tags), source.filterValuesOrNullOf { it.tags }.toList())
            assertEquals(listOf(presence.collectionIds), source.filterValuesOrNullOf { it.collectionIds }.toList())
            assertEquals(listOf(presence.folderIds), source.filterValuesOf { it.folderId }.toList())
        }
    }

    @Test
    fun accountChoicesFollowProfileOrderAndDisabledSectionsStayLazy() = runTest {
        val profiles = flowOf(listOf(createProfile("c"), createProfile("a"), createProfile("b")))
        val accounts = profiles.accountFilterItems(flowOf(setOf("b", "c"))) { it.accountId }
        assertEquals(listOf("c", "b"), accounts.first())
        val unused = flow<List<String>> { error("Disabled section collected") }
        assertEquals(emptyList(), unused.filterSection(false).first())
    }

    @Test
    fun checkedSectionsAndUnknownPrimitivesStayEnabledWithoutScanningTheRest() {
        val present = DSendFilter.ById("a", DSendFilter.ById.What.ACCOUNT)
        val absent = DSendFilter.ById("b", DSendFilter.ById.What.ACCOUNT)
        val index = DSendFilterPresence.of(listOf(createSend(accountId = "a"))) { it }
        assertTrue(setOf(absent).isFilterEnabled("account", setOf("account")) { error("checked") })
        assertFalse(setOf(absent).isFilterEnabled("account", setOf("type")) { it.existsIn(index) })
        assertTrue(setOf(absent).isFilterEnabled("account", emptySet()) { null })
        assertTrue(
            setOf(present, absent).isFilterEnabled("account", emptySet()) {
                assertEquals(present, it)
                it.existsIn(index)
            },
        )
    }
}
