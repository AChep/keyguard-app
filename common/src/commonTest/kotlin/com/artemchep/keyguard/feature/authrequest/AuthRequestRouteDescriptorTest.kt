package com.artemchep.keyguard.feature.authrequest

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.navigation.toRoute
import kotlin.test.Test
import kotlin.test.assertEquals

class AuthRequestRouteDescriptorTest {
    @Test
    fun `access request restores the same request`() {
        val route = AuthRequestRoute(
            accountId = AccountId("account-a"),
            requestId = "request-1",
        )

        val restored = route.descriptor.toRoute()

        assertEquals(route, restored)
    }
}
