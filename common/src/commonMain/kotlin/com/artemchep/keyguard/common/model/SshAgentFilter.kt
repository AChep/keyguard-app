package com.artemchep.keyguard.common.model

import kotlinx.serialization.Serializable

@Serializable
data class SshAgentFilter(
    override val state: Map<String, Set<DFilter.Primitive>> = emptyMap(),
) : KeyAgentFilter {
    fun normalize(): SshAgentFilter = copy(state = state.withoutEmptySections())
}
