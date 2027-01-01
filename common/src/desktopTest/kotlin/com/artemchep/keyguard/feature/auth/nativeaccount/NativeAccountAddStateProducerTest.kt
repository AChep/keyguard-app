package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.URL_PEER_TO_PEER_ACCOUNTS
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAppLinkThisDevice
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.usecase.AddNativeAccount
import com.artemchep.keyguard.common.usecase.AddNativeAccountParams
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardProducerTestScope
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountAddRelayRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountRelayState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeAccountRelayStateProducer
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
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
    fun `back from the relay editor leaves creation settings alone`() = runTest {
        val harness = AddHarness(this, NativeAccountToken.Type.Private)
        val states = harness.states()
        runCurrent()
        val editor = harness.edit(states)
        assertNull(editor.loaded().onSave)
        assertNotNull(editor.loaded().network.relayUrl.onChange).invoke("wss://other.example.com")
        runCurrent()
        assertNotNull(editor.loaded().onSave)
        assertEquals(2, states.loaded().joinActions.size)
        harness.add(states, name = "Ann")
        assertEquals(P2pNetwork(), harness.added.single().network)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `joining and recovering target the stable add screen id on completion`() = runTest {
        repeat(4) { mode ->
            val harness = AddHarness(this, NativeAccountToken.Type.Shareable)
            val states = harness.states()
            runCurrent()
            val state = states.loaded()
            val routes = harness.screen.navigations
            when (mode) {
                0 -> state.joinActions.pickMethod(scan = true)
                1 -> state.joinActions.pickMethod(scan = false)
                2 -> assertNotNull(state.onJoinInvitedClick).invoke()
                else -> assertNotNull(state.onRecoverClick).invoke()
            }
            runCurrent()
            if (mode == 3) {
                val intent = assertIs<NavigationIntent.NavigateToRoute>(routes.last())
                val dialog = intent.route as RouteResultReceiver<ConfirmationResult>
                val key = assertIs<ConfirmationRoute>(dialog.innerRoute).args.items.single().key
                dialog.resultTransmitter(ConfirmationResult.Confirm(mapOf(key to "kit")))
                runCurrent()
            }
            val route = assertIs<NavigationIntent.NavigateToRoute>(routes.last()).route
            assertIs<NativeAccountPairRoute>(route)
            assertEquals("screen", route.addScreenId)
            assertNull(route.accountId)
            // Only a device of one's own may show the code before it has the vault.
            assertEquals(if (mode == 1) PairingMode.SHOW_CODE else PairingMode.SCAN_CODE, route.mode)
            assertEquals(mode == 1, route.codeRelay != null)
            assertEquals(mode == 2, route.invited)
            assertEquals(mode == 3, route.kit != null)
        }
    }

    @Test
    fun `the code this device shows goes to the relay chosen here, and the route hides its token`() = runTest {
        val linked = P2pNetwork(relayUrl = "wss://relay.example.com", accessToken = "linked-token")
        val harness = AddHarness(this, NativeAccountToken.Type.Private, network = linked)
        val states = harness.states()
        runCurrent()
        fun show(): NativeAccountPairRoute {
            states.loaded().joinActions.pickMethod(scan = false)
            runCurrent()
            val route = assertIs<NavigationIntent.NavigateToRoute>(harness.screen.navigations.last()).route
            return assertIs<NativeAccountPairRoute>(route)
        }
        assertEquals(P2pNetwork(), show().codeRelay?.network)

        val editor = harness.edit(states)
        assertNotNull(editor.loaded().onCopyRelay).invoke()
        runCurrent()
        // Not saved yet: the relay is still the one of before.
        assertEquals(P2pNetwork(), show().codeRelay?.network)
        assertNotNull(editor.loaded().onSave).invoke()
        runCurrent()
        val route = show()
        assertEquals(linked, route.codeRelay?.network)
        assertFalse("linked-token" in route.toString())
    }

    @Test
    fun `a private vault adds a private account, and is joined only from another device`() = runTest {
        val harness = AddHarness(this, NativeAccountToken.Type.Private)
        val states = harness.states()
        runCurrent()

        val state = states.loaded()
        assertEquals(2, state.joinActions.size)
        assertNull(state.onJoinInvitedClick)
        assertNull(state.onRecoverClick)

        harness.add(states, name = "Ann")
        assertEquals(NavigationIntent.PopById("screen", exclusive = false), harness.screen.navigations.last())
        assertEquals(
            listOf(AddNativeAccountParams(name = "Ann", password = PASSWORD, type = NativeAccountToken.Type.Private)),
            harness.added,
        )
    }

    @Test
    fun `a shared vault adds a shareable account, and is joined by an invite or a kit too`() = runTest {
        val harness = AddHarness(this, NativeAccountToken.Type.Shareable)
        val states = harness.states()
        runCurrent()

        val state = states.loaded()
        assertEquals(2, state.joinActions.size)
        assertNotNull(state.onJoinInvitedClick)
        assertNotNull(state.onRecoverClick)

        harness.add(states, name = "Ann")
        assertEquals(
            listOf(AddNativeAccountParams(name = "Ann", password = PASSWORD, type = NativeAccountToken.Type.Shareable)),
            harness.added,
        )
    }

    @Test
    fun `linked settings are only copied on request and the token stays out of the draft`() = runTest {
        val linked = P2pNetwork(
            relayUrl = "wss://relay.example.com",
            iceUrl = "https://relay.example.com/ice",
            accessToken = "linked-token",
            relayStorage = false,
        )
        val harness = AddHarness(this, NativeAccountToken.Type.Private, network = linked)
        val states = harness.states()
        runCurrent()
        val editor = harness.edit(states)
        val initial = editor.loaded()
        assertEquals("", initial.network.relayUrl.text)
        assertEquals("", initial.network.iceUrl.text)
        assertEquals("", initial.network.accessToken.text)
        assertTrue(initial.network.relayStorage.checked)
        assertEquals(0, harness.deviceReads)

        assertNotNull(initial.onCopyRelay).invoke()
        runCurrent()
        assertEquals(1, harness.deviceReads)
        assertTrue(states.loaded().relayStorage)
        assertFalse("relay_token" in harness.editor.persisted.keys)
        assertNotNull(editor.loaded().onSave).invoke()
        runCurrent()
        assertEquals("relay.example.com", states.loaded().relayName)
        assertFalse(states.loaded().relayStorage)
        assertEquals(NavigationIntent.PopById("screen", exclusive = false), harness.editor.navigations.single())
        harness.add(states, name = "Ann")
        val params = harness.added.single()
        assertEquals(linked, params.network)
        assertFalse("linked-token" in params.toString())
    }

    @Test
    fun `changing a copied relay clears its token and saves the edited settings`() = runTest {
        val linked = P2pNetwork(relayUrl = "wss://old.example.com", accessToken = "old-token")
        val harness = AddHarness(this, NativeAccountToken.Type.Shareable, network = linked)
        val states = harness.states()
        runCurrent()
        val editor = harness.edit(states)
        assertNotNull(editor.loaded().onCopyRelay).invoke()
        runCurrent()
        assertEquals("old-token", editor.loaded().network.accessToken.text)
        assertNotNull(editor.loaded().network.relayUrl.onChange).invoke(" https://new.example.com ")
        runCurrent()
        assertEquals("", editor.loaded().network.accessToken.text)
        assertNotNull(editor.loaded().network.iceUrl.onChange).invoke(" https://new.example.com/ice ")
        assertNotNull(editor.loaded().network.accessToken.onChange).invoke(" new-token ")
        assertNotNull(editor.loaded().network.relayStorage.onChange).invoke(false)
        runCurrent()
        assertNotNull(editor.loaded().onSave).invoke()
        runCurrent()
        val reopened = harness.edit(states).loaded()
        assertEquals("new-token", reopened.network.accessToken.text)
        assertNull(reopened.onSave)
        harness.add(states, name = "Ann")
        assertEquals(
            P2pNetwork(
                relayUrl = "https://new.example.com",
                iceUrl = "https://new.example.com/ice",
                accessToken = "new-token",
                relayStorage = false,
            ),
            harness.added.single().network,
        )
        assertEquals(1, harness.deviceReads)
    }

    @Test
    fun `invalid settings cannot be saved in the relay editor`() = runTest {
        val harness = AddHarness(this, NativeAccountToken.Type.Private)
        val creation = harness.states()
        runCurrent()
        val states = harness.edit(creation)
        listOf(
            "http://relay.example.com",
            "wss://secret@relay.example.com",
            "wss://relay.example.com?token=secret",
            "wss://relay.example.com/" + "x".repeat(1024),
        ).forEach { url ->
            assertNotNull(states.loaded().network.relayUrl.onChange).invoke(url)
            runCurrent()
            assertNotNull(states.loaded().network.relayUrl.error)
            assertNull(states.loaded().onSave)
        }
        assertNotNull(states.loaded().network.relayUrl.onChange).invoke("wss://relay.example.com")
        assertNotNull(states.loaded().network.iceUrl.onChange).invoke("http://ice.example.com")
        runCurrent()
        assertNotNull(states.loaded().network.iceUrl.error)
        assertNull(states.loaded().onSave)
        assertNotNull(states.loaded().network.iceUrl.onChange).invoke("")
        assertNotNull(states.loaded().network.accessToken.onChange).invoke("bad token")
        runCurrent()
        assertNotNull(states.loaded().network.accessToken.error)
        assertNull(states.loaded().onSave)
        assertNotNull(states.loaded().network.relayUrl.onSetText).invoke("")
        runCurrent()
        assertEquals("", states.loaded().network.accessToken.text)
        assertNotNull(states.loaded().network.accessToken.onChange).invoke("private-token")
        runCurrent()
        assertNotNull(states.loaded().network.accessToken.error)
        assertNull(states.loaded().onSave)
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
    /** The network settings of linked devices on this device. */
    private val network: P2pNetwork = P2pNetwork(),
) {
    val screen = KeyguardProducerTestScope(testScope)
    lateinit var editor: KeyguardProducerTestScope
    var deviceReads = 0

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
                )
                .collect { sink.value = it }
        }
        return sink
    }

    @Suppress("UNCHECKED_CAST")
    fun edit(states: StateFlow<Loadable<NativeAccountAddState>?>): StateFlow<Loadable<NativeAccountRelayState>?> {
        assertNotNull(states.loaded().onRelaySettings).invoke()
        val intent = assertIs<NavigationIntent.NavigateToRoute>(screen.navigations.last())
        val receiver = intent.route as RouteResultReceiver<P2pNetwork>
        val route = assertIs<NativeAccountAddRelayRoute>(receiver.innerRoute)
        val sink = MutableStateFlow<Loadable<NativeAccountRelayState>?>(null)
        val device = object : GetAppLinkThisDevice {
            override fun invoke() = flow {
                deviceReads++
                emit(DAppLinkThisDevice("", network))
            }
        }
        editor = KeyguardProducerTestScope(testScope)
        editor.scope.launch {
            editor.create().nativeAccountRelayStateProducer(route.initial(), device) {
                receiver.resultTransmitter(it)
            }.collect { sink.value = it }
        }
        testScope.runCurrent()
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

private fun <T : Any> StateFlow<Loadable<T>?>.loaded() = assertNotNull(value?.getOrNull())
