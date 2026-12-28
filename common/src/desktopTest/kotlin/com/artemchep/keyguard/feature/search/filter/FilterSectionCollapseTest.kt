package com.artemchep.keyguard.feature.search.filter

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.home.vault.model.FilterItem
import com.artemchep.keyguard.feature.home.vault.model.folderFilters
import com.artemchep.keyguard.feature.home.vault.model.typeFilters
import com.artemchep.keyguard.feature.send.search.createFilter
import com.artemchep.keyguard.feature.send.search.createFilterItemsFlow
import com.artemchep.keyguard.feature.send.search.filter.SendFilterItem
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FilterSectionCollapseTest {
    @Test
    fun collapsePreservesHeadersAndOptionalCatalogChildren() {
        val types = typeFilters(listOf("Login", "Card"), checked = setOf("Login"))
        val folders = folderFilters("Work", "Projects")
        val items = types + folders
        val typeHeader = (types.first() as FilterItem.Section).copy(expanded = false)
        val folderHeader = (folders.first() as FilterItem.Section).copy(expanded = false)
        val cases = listOf(
            emptyList<String>() to items,
            listOf("missing") to items,
            listOf("type") to listOf(typeHeader) + folders,
            listOf("folders") to types + folderHeader,
            listOf("type", "folders") to listOf(typeHeader, folderHeader),
        )
        for ((ids, expected) in cases) {
            val visible = items.applyCollapsedSections(ids, FilterItem::sectionId) { section: FilterItem.Section ->
                section.copy(expanded = false)
            }
            assertEquals(expected, visible, ids.toString())
        }
        val catalog = items.applyCollapsedSections(
            collapsedIds = listOf("type", "folders"),
            sectionId = FilterItem::sectionId,
            includeCollapsedSectionItems = true,
        ) { section: FilterItem.Section -> section.copy(expanded = false) }
        assertEquals(listOf(typeHeader) + types.drop(1) + folderHeader + folders.drop(1), catalog)
    }

    @Test
    fun sendRestoresCollapsedSectionsPerScreenAndReopensThemIndependently() = runTest {
        val store = InMemoryScreenStateStore()
        fun scope(name: String) = newVaultListTestScope(
            screenName = name,
            screenScope = backgroundScope,
            appScope = backgroundScope,
            screenStateStore = store,
            navigationController = RecordingNavigationController(backgroundScope),
            showMessage = RecordingShowMessage(),
            clipboardService = RecordingClipboardService(),
        )

        val sends = flowOf(
            listOf(
                createSend("1", accountId = "a"),
                createSend("2", accountId = "b", type = DSend.Type.File),
            ),
        )
        suspend fun open() = with(scope("send")) {
            createFilterItemsFlow(
                outputGetter = { it },
                outputFlow = sends,
                profileFlow = flowOf(listOf(createProfile("a"), createProfile("b"))),
                cipherGetter = { it },
                cipherFlow = sends,
                input = createFilter(),
            )
        }

        val initial = open().first().items
        val headers = initial.filterIsInstance<SendFilterItem.Section>()
        assertEquals(listOf("account", "type"), headers.map { it.sectionId })
        headers.forEach { assertNotNull(it.onClick).invoke() }
        store.await("ciphers.filter@send") { it["ciphers.sections"] == listOf("account", "type") }
        assertEquals(emptyList(), scope("vault").createFilterSectionCollapseState().collapsedIds.value)

        val restored = open()
        val collapsed = restored.first().items
        assertEquals(listOf("account", "type"), collapsed.map { it.id })
        val account = collapsed.first() as SendFilterItem.Section
        assertFalse(account.expanded)
        assertNotNull(account.onClick).invoke()
        val reopened = restored.first().items
        assertEquals(initial.filter { it.sectionId == "account" }.map { it.id } + "type", reopened.map { it.id })
        assertTrue((reopened.first() as SendFilterItem.Section).expanded)
        assertFalse((reopened.last() as SendFilterItem.Section).expanded)
    }
}
