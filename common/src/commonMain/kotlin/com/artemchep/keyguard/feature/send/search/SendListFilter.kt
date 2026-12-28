package com.artemchep.keyguard.feature.send.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import arrow.core.partially1
import arrow.core.widen
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.DSendFilter
import com.artemchep.keyguard.common.model.DSendFilterPresence
import com.artemchep.keyguard.common.model.displayName
import com.artemchep.keyguard.common.model.existsIn
import com.artemchep.keyguard.common.model.toggleFilterGroup
import com.artemchep.keyguard.ui.icons.iconImageVector
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.feature.home.vault.component.rememberSecretAccentColor
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.search.filter.accountFilterItems
import com.artemchep.keyguard.feature.search.filter.applyCollapsedSections
import com.artemchep.keyguard.feature.search.filter.checkedFilterSections
import com.artemchep.keyguard.feature.search.filter.createFilterSectionCollapseState
import com.artemchep.keyguard.feature.search.filter.filterSection
import com.artemchep.keyguard.feature.search.filter.filterValuesOf
import com.artemchep.keyguard.feature.search.filter.isFilterEnabled
import com.artemchep.keyguard.feature.send.search.filter.FilterSendHolder
import com.artemchep.keyguard.feature.send.search.filter.SendFilterItem
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.ui.icons.IconBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

data class CreateFilterResult(
    val filterFlow: Flow<FilterSendHolder>,
    val onToggle: (String, Set<DSendFilter.Primitive>) -> Unit,
    val onClear: () -> Unit,
)

suspend fun RememberStateFlowScope.createFilter(): CreateFilterResult {
    val emptyState = FilterSendHolder(
        state = mapOf(),
    )

    val filterSink = mutablePersistedFlow<FilterSendHolder, String>(
        key = "ciphers.filters",
        serialize = { json, value ->
            json.encodeToString(value)
        },
        deserialize = { json, value ->
            json.decodeFromString(value)
        },
    ) { emptyState }
    val onClear = {
        filterSink.value = emptyState
    }
    val onToggle = { sectionId: String, filters: Set<DSendFilter.Primitive> ->
        filterSink.update { holder ->
            holder.copy(state = holder.state.toggleFilterGroup(sectionId, filters))
        }
    }
    return CreateFilterResult(
        filterFlow = filterSink,
        onToggle = onToggle,
        onClear = onClear,
    )
}

data class OurFilterResult(
    val rev: Int = 0,
    val items: List<SendFilterItem> = emptyList(),
    val onClear: (() -> Unit)? = null,
)

data class FilterParams(
    val section: Section = Section(),
) {
    data class Section(
        val account: Boolean = true,
        val type: Boolean = true,
        val misc: Boolean = true,
    )
}

suspend fun <
        Output : Any,
        Secret,
        > RememberStateFlowScope.createFilterItemsFlow(
    outputGetter: (Output) -> DSend,
    outputFlow: Flow<List<Output>>,
    profileFlow: Flow<List<DProfile>>,
    cipherGetter: (Secret) -> DSend,
    cipherFlow: Flow<List<Secret>>,
    input: CreateFilterResult,
    params: FilterParams = FilterParams(),
): Flow<OurFilterResult> {
    val sections = createFilterSectionCollapseState()

    val outputPresenceFlow = outputFlow
        .map { list ->
            DSendFilterPresence.of(list, outputGetter)
        }
        .distinctUntilChanged()

    val filterTypesWithCiphers = cipherFlow.filterValuesOf { cipherGetter(it).type }
    val filterAccountsWithCiphers = cipherFlow.filterValuesOf { cipherGetter(it).accountId }

    fun Flow<List<SendFilterItem.ChipItem>>.asFilterSection(
        sectionId: String,
        sectionTitle: String,
        collapse: Boolean = true,
    ) = this
        .combine(input.filterFlow) { items, filterHolder ->
            items
                .map { item ->
                    val shouldBeChecked = filterHolder.state[item.filterSectionId].orEmpty()
                        .containsAll(item.filters)
                    if (shouldBeChecked == item.checked) {
                        return@map item
                    }

                    item.copy(checked = shouldBeChecked)
                }
        }
        .distinctUntilChanged()
        .map { items ->
            if (items.size <= 1 && collapse || items.isEmpty()) {
                // Do not show a single filter item.
                return@map emptyList<SendFilterItem>()
            }

            items
                .widen<SendFilterItem, SendFilterItem.ChipItem>()
                .toMutableList()
                .apply {
                    val sectionItem = SendFilterItem.Section(
                        sectionId = sectionId,
                        text = sectionTitle,
                        onClick = { sections.toggle(sectionId) },
                    )
                    add(0, sectionItem)
                }
        }

    val typeSectionId = "type"
    val accountSectionId = "account"
    val miscSectionId = "misc"

    fun createFilterAction(
        sectionId: String,
        filter: Set<DSendFilter.Primitive>,
        filterSectionId: String = sectionId,
        title: String,
        text: String? = null,
        tint: AccentColors? = null,
        icon: ImageVector? = null,
    ) = SendFilterItem.ChipItem(
        sectionId = sectionId,
        filterSectionId = filterSectionId,
        filters = filter,
        leading = when {
            icon != null -> {
                // composable
                {
                    IconBox(main = icon)
                }
            }

            tint != null -> {
                // composable
                {
                    Box(
                        modifier = Modifier
                            .padding(2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val color = rememberSecretAccentColor(
                            accentLight = tint.light,
                            accentDark = tint.dark,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(color, CircleShape),
                        )
                    }
                }
            }

            else -> null
        },
        title = title,
        text = text,
        onClick = input.onToggle
            .partially1(filterSectionId)
            .partially1(filter),
        checked = false,
    )

    fun createAccountFilterAction(
        accountIds: Set<String?>,
        title: String,
        text: String,
        tint: AccentColors? = null,
        icon: ImageVector? = null,
    ) = createFilterAction(
        sectionId = accountSectionId,
        filter = accountIds
            .asSequence()
            .map { accountId ->
                DSendFilter.ById(
                    id = accountId,
                    what = DSendFilter.ById.What.ACCOUNT,
                )
            }
            .toSet(),
        title = title,
        text = text,
        tint = tint,
        icon = icon,
    )

    suspend fun createTypeFilterAction(
        type: DSend.Type,
    ) = createFilterAction(
        sectionId = typeSectionId,
        filter = setOf(
            DSendFilter.ByType(type),
        ),
        title = translate(type.titleH()),
        icon = type.iconImageVector(),
    )

    val filterAccountListFlow = profileFlow
        .accountFilterItems(filterAccountsWithCiphers) { profile ->
            createAccountFilterAction(
                accountIds = setOf(profile.accountId),
                title = profile.displayName,
                text = profile.accountHost,
                tint = profile.accentColor,
            )
        }
        .asFilterSection(
            sectionId = accountSectionId,
            sectionTitle = translate(Res.string.account),
        )
        .filterSection(params.section.account)

    val filterTypesAll = listOf(
        DSend.Type.Text to createTypeFilterAction(
            type = DSend.Type.Text,
        ),
        DSend.Type.File to createTypeFilterAction(
            type = DSend.Type.File,
        ),
        DSend.Type.Item to createTypeFilterAction(
            type = DSend.Type.Item,
        ),
    )

    val filterTypeListFlow = filterTypesWithCiphers
        .map { types ->
            filterTypesAll.mapNotNull { (type, item) ->
                item.takeIf { type in types }
            }
        }
        .asFilterSection(
            sectionId = typeSectionId,
            sectionTitle = translate(Res.string.type),
        )
        .filterSection(params.section.type)

    val filterMiscAll = listOf<SendFilterItem.ChipItem>(
    )

    val filterMiscListFlow = flowOf(Unit)
        .map {
            filterMiscAll
        }
        .asFilterSection(
            sectionId = miscSectionId,
            sectionTitle = translate(Res.string.misc),
            collapse = false,
        )
        .filterSection(params.section.misc)

    return combine(
        filterAccountListFlow,
        filterTypeListFlow,
        filterMiscListFlow,
    ) { a -> a.flatMap { it } }
        .combine(sections.collapsedIds) { items, collapsedIds ->
            items.applyCollapsedSections(
                collapsedIds = collapsedIds,
                sectionId = SendFilterItem::sectionId,
            ) { section: SendFilterItem.Section -> section.copy(expanded = false) }
        }
        .combine(outputPresenceFlow) { items, presence ->
            val checkedSections = items.checkedFilterSections(SendFilterItem::sectionId)
            items.map { item ->
                if (item !is SendFilterItem.ChipItem) return@map item
                val enabled = item.filters.isFilterEnabled(item.sectionId, checkedSections) {
                    it.existsIn(presence)
                }
                if (enabled) item else item.copy(onClick = null)
            }
        }
        .combine(input.filterFlow) { a, b ->
            OurFilterResult(
                rev = b.id,
                items = a,
                onClear = input.onClear.takeIf { b.id != 0 },
            )
        }
        .flowOn(Dispatchers.Default)
}
