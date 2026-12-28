package com.artemchep.keyguard.common.model

import kotlinx.serialization.Serializable

@Serializable
data class GpgAgentFilter(
    override val state: Map<String, Set<DFilter.Primitive>> = emptyMap(),
) : KeyAgentFilter {
    fun normalize(): GpgAgentFilter = copy(state = state.withoutEmptySections())
}
