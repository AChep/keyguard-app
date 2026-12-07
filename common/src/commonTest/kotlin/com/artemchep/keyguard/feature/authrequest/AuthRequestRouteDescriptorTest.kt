package com.artemchep.keyguard.feature.authrequest

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.navigation.toDeepLink
import com.artemchep.keyguard.feature.navigation.toRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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

    @Test
    fun `access request has no deep link`() {
        val route = AuthRequestRoute(
            accountId = AccountId("account-a"),
            requestId = "request-1",
        )

        assertNull(route.descriptor.toDeepLink())
    }

    @Test
    fun `access requests of an account restore the same account`() {
        val route = AuthRequestsRoute(
            accountId = AccountId("account-a"),
        )

        val restored = route.descriptor.toRoute()

        assertEquals(route, restored)
    }

    @Test
    fun `access requests of an account have no deep link`() {
        val route = AuthRequestsRoute(
            accountId = AccountId("account-a"),
        )

        assertNull(route.descriptor.toDeepLink())
    }
}
