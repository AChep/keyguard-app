package com.artemchep.keyguard.feature.servicedirectory

import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.twofa.TwoFaServiceInfo
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.search.list.newSearchListTestScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ServiceDirectoryViewStateProducerTest {
    @Test
    fun `the detail shows the service and closes itself`() = runTest {
        val navigation = RecordingNavigationController(backgroundScope)
        val scope = newSearchListTestScope("service_view", backgroundScope, navigation)
        val service = TwoFaServiceInfo(name = "Alpha", domain = "alpha.example.com")
        val loadable = scope.serviceDirectoryViewStateProducer(service).first()
        val state = assertIs<Loadable.Ok<ServiceDirectoryViewState<TwoFaServiceInfo>>>(loadable).value
        assertEquals(service, state.model)

        state.onClose()
        assertEquals(
            listOf<NavigationIntent>(NavigationIntent.PopById("service_view", exclusive = false)),
            navigation.intents,
        )
    }
}
