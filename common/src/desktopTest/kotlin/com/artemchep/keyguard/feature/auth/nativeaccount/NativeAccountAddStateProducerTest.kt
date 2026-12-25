package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.URL_PEER_TO_PEER_ACCOUNTS
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.usecase.AddNativeAccount
import com.artemchep.keyguard.common.usecase.AddNativeAccountParams
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetKeyguardNetworkSettings
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardProducerTestScope
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeAccountAddStateProducerTest {
    @Test
    @Suppress("UNCHECKED_CAST")
    fun `joining and recovering target the stable add screen id on completion`() = runTest {
        repeat(3) { mode ->
            val harness = AddHarness(this, NativeAccountToken.Type.Shareable)
            val states = harness.states()
            runCurrent()
            val state = states.loaded()
            val routes = harness.screen.navigations
            val click = listOf(state.onJoinClick, state.onJoinInvitedClick, state.onRecoverClick)[mode]
            assertNotNull(click).invoke()
            runCurrent()
            if (mode == 2) {
                val intent = assertIs<NavigationIntent.NavigateToRoute>(routes.last())
                val dialog = intent.route as RouteResultReceiver<ConfirmationResult>
                val key = assertIs<ConfirmationRoute>(dialog.innerRoute).args.items.single().key
                dialog.resultTransmitter(ConfirmationResult.Confirm(mapOf(key to "kit")))
                runCurrent()
            }
            val route = assertIs<NavigationIntent.NavigateToRoute>(routes.last()).route
            assertEquals("screen", assertIs<NativeAccountPairRoute>(route).addScreenId)
        }
    }

    @Test
    fun `a private vault adds a private account, and is joined only from another device`() = runTest {
        val harness = AddHarness(this, NativeAccountToken.Type.Private)
        val states = harness.states()
        runCurrent()

        val state = states.loaded()
        assertNotNull(state.onJoinClick)
        assertNull(state.onJoinInvitedClick)
        assertNull(state.onRecoverClick)

        harness.add(states, name = "Ann")
        assertEquals(NavigationIntent.PopById("screen", exclusive = false), harness.screen.navigations.last())
        assertEquals(
            listOf(AddNativeAccountParams(name = "Ann", password = PASSWORD, type = NativeAccountToken.Type.Private)),
            harness.added,
        )
        // The type comes from the route: the screen keeps the name and the relay storage.
        assertEquals(setOf("name", "relay_storage"), harness.screen.persisted.keys)
    }

    @Test
    fun `a shared vault adds a shareable account, and is joined by an invite or a kit too`() = runTest {
        val harness = AddHarness(this, NativeAccountToken.Type.Shareable)
        val states = harness.states()
        runCurrent()

        val state = states.loaded()
        assertNotNull(state.onJoinClick)
        assertNotNull(state.onJoinInvitedClick)
        assertNotNull(state.onRecoverClick)

        harness.add(states, name = "Ann")
        assertEquals(
            listOf(AddNativeAccountParams(name = "Ann", password = PASSWORD, type = NativeAccountToken.Type.Shareable)),
            harness.added,
        )
        assertEquals(setOf("name", "relay_storage"), harness.screen.persisted.keys)
    }

    @Test
    fun `relay storage starts as linked devices have it, and the person's choice is added with the account`() =
        runTest {
            // Linked devices keep it off: so does a new account, unless the person turns it on.
            val off = AddHarness(this, NativeAccountToken.Type.Private, linkedDevicesStorage = false)
            val offStates = off.states()
            runCurrent()
            assertFalse(offStates.loaded().relayStorage.checked)
            off.add(offStates, name = "Ann")
            assertFalse(off.added.single().relayStorage)

            // On by default; turned off on the screen.
            val on = AddHarness(this, NativeAccountToken.Type.Private)
            val onStates = on.states()
            runCurrent()
            assertTrue(onStates.loaded().relayStorage.checked)
            assertNotNull(onStates.loaded().relayStorage.onChange).invoke(false)
            runCurrent()
            assertFalse(onStates.loaded().relayStorage.checked)
            on.add(onStates, name = "Ann")
            assertFalse(on.added.single().relayStorage)
        }

    @Test
    fun `how it works opens the peer-to-peer accounts website for both vault types`() = runTest {
        NativeAccountToken.Type.entries.forEach { type ->
            val harness = AddHarness(this, type)
            val states = harness.states()
            runCurrent()

            states.loaded().onGuideClick()
            runCurrent()
            val intent = assertIs<NavigationIntent.NavigateToBrowser>(harness.screen.navigations.single())
            assertEquals(URL_PEER_TO_PEER_ACCOUNTS, intent.url)
        }
    }
}

private const val PASSWORD = "password"

private class AddHarness(
    private val testScope: TestScope,
    private val type: NativeAccountToken.Type,
    /** The relay storage of linked devices on this device; null where the app has no settings. */
    private val linkedDevicesStorage: Boolean? = null,
) {
    val screen = KeyguardProducerTestScope(testScope)

    /** The accounts added, in order. */
    val added = mutableListOf<AddNativeAccountParams>()

    private val addNativeAccount = object : AddNativeAccount {
        override fun invoke(params: AddNativeAccountParams): IO<AccountId> = {
            added += params
            AccountId("new")
        }
    }

    private val confirmAccessByPassword = object : ConfirmAccessByPasswordUseCase {
        override fun invoke(password: String): IO<Boolean> = { password == PASSWORD }
    }

    fun states(): StateFlow<Loadable<NativeAccountAddState>?> {
        val sink = MutableStateFlow<Loadable<NativeAccountAddState>?>(null)
        screen.scope.launch {
            screen.create()
                .nativeAccountAddStateProducer(
                    type = type,
                    addNativeAccount = addNativeAccount,
                    confirmationRouteFactory = ConfirmationRouteFactoryDefault,
                    confirmAccessByPassword = confirmAccessByPassword,
                    getNetworkSettings = linkedDevicesStorage?.let { storage ->
                        object : GetKeyguardNetworkSettings {
                            override fun invoke(group: P2pGroupId): Flow<P2pNetwork?> =
                                flowOf(P2pNetwork(relayStorage = storage))
                        }
                    },
                )
                .collect { sink.value = it }
        }
        return sink
    }

    /** Types the [name], adds the account and enters the app password. */
    @Suppress("UNCHECKED_CAST")
    fun add(
        states: StateFlow<Loadable<NativeAccountAddState>?>,
        name: String,
    ) {
        assertNotNull(states.loaded().name.onChange).invoke(name)
        testScope.runCurrent()
        assertNotNull(states.loaded().onAddClick).invoke()
        testScope.runCurrent()

        val intent = assertIs<NavigationIntent.NavigateToRoute>(screen.navigations.last())
        val receiver = intent.route as RouteResultReceiver<ConfirmationResult>
        val dialog = assertIs<ConfirmationRoute>(receiver.innerRoute)
        val key = dialog.args.items.single().key
        receiver.resultTransmitter(ConfirmationResult.Confirm(mapOf(key to PASSWORD)))
        testScope.runCurrent()
    }
}

private fun StateFlow<Loadable<NativeAccountAddState>?>.loaded() = assertNotNull(value?.getOrNull())
