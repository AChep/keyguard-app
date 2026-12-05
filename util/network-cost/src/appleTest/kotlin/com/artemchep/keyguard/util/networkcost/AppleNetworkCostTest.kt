package com.artemchep.keyguard.util.networkcost

import kotlin.test.Test
import kotlin.test.assertEquals

class AppleNetworkCostTest {
    @Test
    fun unsatisfiedPathIsUnknown() {
        assertEquals(NetworkCost.UNKNOWN, networkCost(satisfied = false, expensive = false, constrained = false))
        assertEquals(NetworkCost.UNKNOWN, networkCost(satisfied = false, expensive = true, constrained = true))
    }

    @Test
    fun expensiveOrConstrainedPathIsMetered() {
        assertEquals(NetworkCost.METERED, networkCost(satisfied = true, expensive = true, constrained = false))
        assertEquals(NetworkCost.METERED, networkCost(satisfied = true, expensive = false, constrained = true))
    }

    @Test
    fun otherSatisfiedPathIsUnmetered() {
        assertEquals(NetworkCost.UNMETERED, networkCost(satisfied = true, expensive = false, constrained = false))
    }
}
