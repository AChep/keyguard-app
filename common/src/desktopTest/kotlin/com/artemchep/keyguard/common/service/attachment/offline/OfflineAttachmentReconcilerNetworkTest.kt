package com.artemchep.keyguard.common.service.attachment.offline

import com.artemchep.keyguard.util.networkcost.NetworkCost
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The pins of the setting wait for a network the setting allows. */
class OfflineAttachmentReconcilerNetworkTest {
    @Test
    fun `a pin of the setting is not fetched on a metered network`() = withRealGateFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.networkCost.value = NetworkCost.METERED

        fixture.offlineAll.value = true
        fixture.reconcileAndAwait(accountId = TEST_ACCOUNT_ID, resetAttempts = true)

        // The setting still pins the attachment.
        val pin = fixture.pin()
        assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
        assertNull(pin.offlineCopy)
        assertNull(pin.error)
        assertEquals(emptyList(), fixture.fetcher.launched)
        assertEquals(0, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `a pin by hand is fetched on a metered network`() = withRealGateFixture { fixture ->
        fixture.addAccount()
        // With the setting on, the gate watches the network.
        fixture.offlineAll.value = true
        fixture.putCipher(CONTENT)
        fixture.networkCost.value = NetworkCost.METERED
        val first = assertNotNull(fixture.pinAndAwait().offlineCopy)

        fixture.fileStore.delete(TEST_ACCOUNT_ID, first.fileId)
        fixture.reconcileAndAwait()

        val pin = fixture.pin()
        assertNotEquals(first.fileId, pin.offlineCopy?.fileId)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
        assertEquals(2, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `an unmetered network starts the fetches of the setting`() = withRealGateFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.networkCost.value = NetworkCost.METERED
        fixture.offlineAll.value = true
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        assertNull(fixture.pin().offlineCopy)
        assertEquals(0, fixture.sourceLoader.requests.get())

        fixture.networkCost.value = NetworkCost.UNMETERED
        awaitLaunchedRun(fixture)

        val pin = fixture.pin()
        assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `turning the setting on fetches its pins on an unmetered network`() = withRealGateFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)

        // The setting and the gate it opens change one after the other:
        // one run pins the attachments, the next one fetches them.
        fixture.offlineAll.value = true
        repeat(2) { awaitLaunchedRun(fixture) }

        val pin = fixture.pin()
        assertEquals(AttachmentOfflineKeptBy.RULE, pin.keptBy)
        assertContentEquals(CONTENT, fixture.readCopy(pin))
    }

    @Test
    fun `a network that is metered for a while starts the fetches again`() = withRealGateFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.offlineAll.value = true
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        val first = assertNotNull(fixture.pin().offlineCopy)
        // A run would fetch the copy again.
        fixture.fileStore.delete(TEST_ACCOUNT_ID, first.fileId)

        fixture.networkCost.value = NetworkCost.METERED
        awaitLaunchedRun(fixture)
        assertEquals(1, fixture.sourceLoader.requests.get())

        fixture.networkCost.value = NetworkCost.UNMETERED
        awaitLaunchedRun(fixture)
        val second = assertNotNull(fixture.pin().offlineCopy)
        assertNotEquals(first.fileId, second.fileId)
        assertEquals(2, fixture.sourceLoader.requests.get())
    }

    @Test
    fun `a relaunch runs once after the network changed between launches`() = withRealGateFixture { fixture ->
        fixture.addAccount()
        fixture.putCipher(CONTENT)
        fixture.networkCost.value = NetworkCost.METERED
        fixture.offlineAll.value = true
        val launched = fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        assertNull(fixture.pin().offlineCopy)

        // The network changes while no reconciler runs.
        launched.cancel()
        fixture.networkCost.value = NetworkCost.UNMETERED
        val relaunched = fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        val copy = assertNotNull(fixture.pin().offlineCopy)
        assertEquals(1, fixture.sourceLoader.requests.get())
        // A run would fetch the copy again.
        fixture.fileStore.delete(TEST_ACCOUNT_ID, copy.fileId)

        // The app launches the reconciler again each time it starts.
        relaunched.cancel()
        fixture.reconciler.launch(backgroundScope)
        awaitLaunchedRun(fixture)
        assertEquals(copy, fixture.pin().offlineCopy)
        assertEquals(1, fixture.sourceLoader.requests.get())
    }
}

/** The fixture over the real network gate. */
private fun withRealGateFixture(
    block: suspend TestScope.(OfflineAttachmentTestFixture) -> Unit,
) = withOfflineAttachmentFixture(realNetworkGate = true, block = block)

private val CONTENT = "offline attachment".encodeToByteArray()
