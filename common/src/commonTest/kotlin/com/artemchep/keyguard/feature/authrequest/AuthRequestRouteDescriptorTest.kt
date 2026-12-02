package com.artemchep.keyguard.feature.authrequest

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.navigation.RouteDescriptor
import com.artemchep.keyguard.feature.navigation.routeDescriptorFromDeepLink
import com.artemchep.keyguard.feature.navigation.toDeepLink
import com.artemchep.keyguard.feature.navigation.toRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AuthRequestRouteDescriptorTest {
    @Test
    fun `access request deep link opens the same request`() {
        val route = AuthRequestRoute(
            accountId = AccountId("account-a"),
            requestId = "request-1",
        )

        val url = requireNotNull(route.descriptor.toDeepLink())
        val restored = routeDescriptorFromDeepLink(url)?.toRoute()

        assertEquals(route, restored)
    }

    @Test
    fun `access requests deep link opens the hub of all the accounts`() {
        val route = AuthRequestsRoute

        val url = requireNotNull(route.descriptor.toDeepLink())
        val restored = routeDescriptorFromDeepLink(url)?.toRoute()

        assertEquals(route, restored)
    }

    @Test
    fun `access request deep link without a request id opens nothing`() {
        val url = requireNotNull(RouteDescriptor.AuthRequest("account-a", "request-1").toDeepLink())
            .replace("requestId=", "unknownId=")

        assertNull(routeDescriptorFromDeepLink(url))
    }
}
