package com.artemchep.keyguard.feature.search.filter

import com.artemchep.keyguard.feature.home.vault.screen.VaultListPersistence
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.search.filter.model.FilterItemModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal suspend fun RememberStateFlowScope.createFilterSectionCollapseState(): FilterSectionCollapseState {
    val disk = loadDiskHandle(VaultListPersistence.DISK_FILTER)
    val ids = mutablePersistedFlow<List<String>>(
        key = VaultListPersistence.KEY_SECTIONS,
        storage = PersistedStorage.InDisk(disk),
    ) { emptyList() }
    return FilterSectionCollapseState(ids)
}

internal class FilterSectionCollapseState(private val ids: MutableStateFlow<List<String>>) {
    val collapsedIds = ids.asStateFlow()

    fun toggle(sectionId: String) {
        ids.update { if (sectionId in it) it - sectionId else it + sectionId }
    }
}

/** Mark collapsed headers, retaining their children only for clients that need the full catalog. */
internal inline fun <T : FilterItemModel, reified Section : T> List<T>.applyCollapsedSections(
    collapsedIds: List<String>,
    sectionId: (T) -> String,
    includeCollapsedSectionItems: Boolean = false,
    collapse: (Section) -> Section,
): List<T> {
    if (collapsedIds.isEmpty()) return this
    return buildList {
        var hiddenSection: String? = null
        for (item in this@applyCollapsedSections) {
            val id = sectionId(item)
            if (item is Section) {
                hiddenSection = id.takeIf { it in collapsedIds }
                add(if (hiddenSection != null) collapse(item) else item)
            } else if (includeCollapsedSectionItems || id != hiddenSection) {
                add(item)
            }
        }
    }
}
