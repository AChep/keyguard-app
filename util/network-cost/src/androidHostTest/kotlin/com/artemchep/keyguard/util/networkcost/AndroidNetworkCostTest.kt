package com.artemchep.keyguard.util.networkcost

import android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED
import android.net.NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED
import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidNetworkCostTest {
    @Test
    fun networkWithoutTheCapabilityIsMetered() {
        assertEquals(NetworkCost.METERED, networkCost(36) { false })
    }

    @Test
    fun notMeteredNetworkIsUnmetered() {
        for (sdkInt in listOf(26, 30, 36)) {
            assertEquals(NetworkCost.UNMETERED, networkCost(sdkInt) { it == NET_CAPABILITY_NOT_METERED })
        }
    }

    @Test
    fun temporarilyNotMeteredCountsFromAndroid11() {
        val hasCapability = { id: Int -> id == NET_CAPABILITY_TEMPORARILY_NOT_METERED }
        assertEquals(NetworkCost.METERED, networkCost(29, hasCapability))
        assertEquals(NetworkCost.UNMETERED, networkCost(30, hasCapability))
    }
}
