package com.artemchep.keyguard.feature.send.search.filter

import com.artemchep.keyguard.common.model.DSendFilter
import com.artemchep.keyguard.common.model.filterRevision
import com.artemchep.keyguard.common.model.groupedFilter

@kotlinx.serialization.Serializable
data class FilterSendHolder(
    val state: Map<String, Set<DSendFilter.Primitive>>,
) {
    val filter by lazy { state.groupedFilter(or = DSendFilter::Or, and = DSendFilter::And) }

    val activeFilter: DSendFilter?
        get() = if (state.isEmpty()) null else filter

    val id: Int = state.filterRevision { it.key }
}
