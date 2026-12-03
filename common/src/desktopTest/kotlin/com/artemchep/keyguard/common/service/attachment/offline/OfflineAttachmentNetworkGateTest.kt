package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.common.model.AttachmentsOfflineNetwork
import com.artemchep.keyguard.util.networkcost.NetworkCost
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineAttachmentNetworkGateTest {
    @Test
    fun `any network is always open`() = gateTest(
        network = AttachmentsOfflineNetwork.ANY,
        cost = NetworkCost.METERED,
    ) { test ->
        test.cost.value = NetworkCost.UNKNOWN
        runCurrent()
        test.cost.value = NetworkCost.METERED
        runCurrent()

        assertEquals(listOf(true), test.values)
    }

    @Test
    fun `any network watches no network`() = gateTest(
        network = AttachmentsOfflineNetwork.ANY,
        cost = NetworkCost.METERED,
    ) { test ->
        test.offlineAll.value = false
        runCurrent()
        test.offlineAll.value = true
        runCurrent()

        assertEquals(listOf(true, false, true), test.values)
        assertEquals(0, test.subscriptions.get())
    }

    @Test
    fun `the gate is closed and watches no network while the setting is off`() = gateTest(
        offlineAll = false,
        cost = NetworkCost.UNMETERED,
    ) { test ->
        test.network.value = AttachmentsOfflineNetwork.ANY
        runCurrent()
        test.network.value = AttachmentsOfflineNetwork.UNMETERED
        runCurrent()

        assertEquals(listOf(false), test.values)
        assertEquals(0, test.subscriptions.get())
    }

    @Test
    fun `turning the setting on keeps the gate closed until the first cost and then follows it`() = runTest {
        val offlineAll = MutableStateFlow(false)
        // A monitor that has not reported a cost yet.
        val cost = MutableSharedFlow<NetworkCost>()
        val gate = createNetworkGate(
            scope = backgroundScope,
            offlineAll = offlineAll,
            network = MutableStateFlow(AttachmentsOfflineNetwork.UNMETERED),
            networkCost = cost,
        )
        val values = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            gate.allowsRuleFetches.toList(values)
        }
        runCurrent()
        assertEquals(0, cost.subscriptionCount.value)

        offlineAll.value = true
        runCurrent()
        assertEquals(listOf(false), values)
        assertEquals(1, cost.subscriptionCount.value)

        cost.emit(NetworkCost.UNMETERED)
        runCurrent()
        cost.emit(NetworkCost.METERED)
        runCurrent()

        assertEquals(listOf(false, true, false), values)
    }

    @Test
    fun `turning the setting off closes the gate and stops watching the network`() = gateTest(
        cost = NetworkCost.UNMETERED,
    ) { test ->
        assertEquals(1, test.cost.subscriptionCount.value)

        test.offlineAll.value = false
        runCurrent()
        assertEquals(0, test.cost.subscriptionCount.value)
        test.cost.value = NetworkCost.METERED
        runCurrent()
        test.cost.value = NetworkCost.UNMETERED
        runCurrent()

        assertEquals(listOf(true, false), test.values)
        assertEquals(1, test.subscriptions.get())
    }

    @Test
    fun `a metered network closes the gate and an unmetered one opens it`() = gateTest(
        cost = NetworkCost.UNMETERED,
    ) { test ->
        test.cost.value = NetworkCost.METERED
        runCurrent()
        test.cost.value = NetworkCost.UNMETERED
        runCurrent()

        assertEquals(listOf(true, false, true), test.values)
    }

    @Test
    fun `an unknown cost first opens the gate`() = gateTest(
        cost = NetworkCost.UNKNOWN,
    ) { test ->
        assertEquals(listOf(true), test.values)
    }

    @Test
    fun `an unknown cost after a metered one keeps the gate closed`() = gateTest(
        cost = NetworkCost.METERED,
    ) { test ->
        // As mobile data that goes away.
        test.cost.value = NetworkCost.UNKNOWN
        runCurrent()

        assertEquals(listOf(false), test.values)
    }

    @Test
    fun `an unknown cost after an unmetered one keeps the gate open`() = gateTest(
        cost = NetworkCost.UNMETERED,
    ) { test ->
        test.cost.value = NetworkCost.UNKNOWN
        runCurrent()

        assertEquals(listOf(true), test.values)
    }

    @Test
    fun `the gate follows the setting`() = gateTest(
        cost = NetworkCost.METERED,
    ) { test ->
        test.network.value = AttachmentsOfflineNetwork.ANY
        runCurrent()
        test.network.value = AttachmentsOfflineNetwork.UNMETERED
        runCurrent()

        assertEquals(listOf(false, true, false), test.values)
    }

    @Test
    fun `the listeners share one watch of the network`() = gateTest(
        cost = NetworkCost.UNMETERED,
    ) { test ->
        val other = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            test.gate.allowsRuleFetches.toList(other)
        }
        runCurrent()

        assertEquals(listOf(true), other)
        assertEquals(1, test.cost.subscriptionCount.value)
    }
}

private class GateTest(
    val offlineAll: MutableStateFlow<Boolean>,
    val network: MutableStateFlow<AttachmentsOfflineNetwork>,
    val cost: MutableStateFlow<NetworkCost>,
    /** How many times the gate started to watch the network. */
    val subscriptions: AtomicInteger,
    val gate: OfflineAttachmentNetworkGate,
) {
    /** What a listener of the gate got. */
    val values = mutableListOf<Boolean>()
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun gateTest(
    offlineAll: Boolean = true,
    network: AttachmentsOfflineNetwork = AttachmentsOfflineNetwork.UNMETERED,
    cost: NetworkCost,
    block: suspend TestScope.(GateTest) -> Unit,
) = runTest {
    val offlineAllFlow = MutableStateFlow(offlineAll)
    val networkFlow = MutableStateFlow(network)
    val costFlow = MutableStateFlow(cost)
    val subscriptions = AtomicInteger()
    val test = GateTest(
        offlineAll = offlineAllFlow,
        network = networkFlow,
        cost = costFlow,
        subscriptions = subscriptions,
        gate = createNetworkGate(
            scope = backgroundScope,
            offlineAll = offlineAllFlow,
            network = networkFlow,
            networkCost = costFlow.onStart { subscriptions.incrementAndGet() },
        ),
    )
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        test.gate.allowsRuleFetches.toList(test.values)
    }
    runCurrent()
    block(test)
}
