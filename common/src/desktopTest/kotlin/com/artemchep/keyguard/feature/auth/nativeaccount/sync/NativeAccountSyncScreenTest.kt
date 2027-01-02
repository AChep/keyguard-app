@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairingMethodActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAddDevice
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.keyboardScene
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.wizard.WizardPreview
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/** The other devices of the account on its sync screen. */
class NativeAccountSyncScreenTest {
    private val now = Clock.System.now()
    private val laptop =
        syncDevice("MacBook Air", lastSeen = now - 2.days, changes = "12 changes", oldest = now - 3.hours)
    private val phone = syncDevice("Pixel 9", connected = true, statusText = "Connected now")
    private val guest = syncDevice("Sam, ThinkPad", statusText = "Never connected")

    @Test
    fun `the expanded sync button exposes an accessible name and action`() {
        var clicks = 0
        withScreen(syncState(listOf(phone)).copy(onSyncNow = { clicks++ }), width = 1100) {
            val button = mergedNodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Sync now")
            }
            assertTrue(button.boundsInRoot.right <= 768f)
            assertFalse(SemanticsProperties.Disabled in button.config)
            button.config[SemanticsActions.OnClick].action!!()
            assertEquals(1, clicks)
        }
    }

    @Test
    fun `syncing keeps the device list in place and labels the disabled button`() {
        val state = syncState(listOf(phone))
        var idleTop = 0f
        withScreen(state) {
            idleTop = nodeWithText("OTHER DEVICES").boundsInRoot.top
        }
        val busy = state.copy(route = state.route.copy(busy = true), syncing = true, onSyncNow = null)
        withScreen(busy) {
            assertEquals(idleTop, nodeWithText("OTHER DEVICES").boundsInRoot.top)
            val button = mergedNodes().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Syncing")
            }
            assertTrue(SemanticsProperties.Disabled in button.config)
            assertNull(button.config.getOrNull(SemanticsActions.OnClick))
            // A collapsed, icon-only indicator would be square.
            assertTrue(button.boundsInRoot.width > button.boundsInRoot.height)
        }
    }

    @Test
    fun `the other devices are between the headline and the relay, in their order`() {
        withScreen(syncState(listOf(laptop, phone, guest))) {
            val texts = listOf(
                "In sync",
                "OTHER DEVICES",
                "MacBook Air",
                "Pixel 9",
                "Sam, ThinkPad",
                "Relay server",
                "Syncing",
            )
            val tops = texts.map { nodeWithText(it).boundsInRoot.top }
            assertEquals(tops.sorted(), tops)
        }
    }

    @Test
    fun `relay server opens settings and leaves the switch off the sync screen`() {
        var opened = false
        withScreen(syncState(listOf(phone)).copy(onRelaySettings = { opened = true })) {
            assertNull(nodeWithTextOrNull("Relay storage"))
            assertTrue("Connected to the relay" in nodeWithText("Relay server").texts())
            clickText("Relay server")
            assertTrue(opened)
        }
    }

    @Test
    fun `each device reads out as one item that does nothing`() {
        withScreen(syncState(listOf(laptop, phone, guest))) {
            val rows = listOf(
                listOf("MacBook Air", "Last seen 2d ago", "Oldest change 3h ago", "12 changes"),
                listOf("Pixel 9", "Connected now"),
                listOf("Sam, ThinkPad", "Never connected"),
            )
            rows.forEach { texts ->
                val node = nodeWithText(texts.first())
                assertEquals(texts, node.texts())
                assertNull(node.config.getOrNull(SemanticsActions.OnClick))
                assertFalse(SemanticsProperties.Disabled in node.config)
            }
        }
    }

    @Test
    fun `a change written a moment ago says so`() {
        withScreen(syncState(listOf(laptop.copy(oldest = now)))) {
            nodeWithText("Oldest change just now")
        }
    }

    @Test
    fun `one other device is on the list, and without one there is no section`() {
        withScreen(syncState(listOf(phone))) {
            nodeWithText("OTHER DEVICES")
            nodeWithText("Pixel 9")
        }
        // Without linked devices, the button asks who shows the code.
        val picked = mutableListOf<Boolean>()
        val add = NativeAddDevice(actions = pairingMethodActions { picked += it })
        withScreen(syncState(emptyList(), addDevice = add)) {
            assertNull(nodeWithTextOrNull("OTHER DEVICES"))
            assertNull(nodeWithTextOrNull("ACTIVITY"))
            for (method in listOf("Scan a code", "Show a code")) {
                clickText("Add a device")
                advanceTimeBy(300)
                clickMenuOption(method)
                advanceTimeBy(300)
            }
            assertEquals(listOf(true, false), picked)
        }
    }

    @Test
    fun `a device keeps its texts whole on a narrow window with large text`() {
        val long = syncDevice(
            label = "Samantha, Studio workstation under the desk",
            lastSeen = now - 12.days,
            changes = "1204 changes",
            oldest = now - 9.days,
        )
        var opened = false
        val details = FlatItemAction(title = TextHolder.Value("Details"), onClick = { opened = true })
        val link = long.copy(device = long.device.copy(details = details))
        withScreen(syncState(listOf(link, laptop)), width = 360, fontScale = 2f) {
            val action = nodeWithText(link.device.label).config[SemanticsActions.OnClick]
            assertEquals("Device details", action.label)
            clickText(link.device.label)
            assertTrue(opened)
            val headline = nodeWithText("In sync")
            assertTrue(SemanticsProperties.Heading in headline.config)
            assertTrue(headline.boundsInRoot.bottom <= nodeWithText("OTHER DEVICES").boundsInRoot.top)
            listOf(long.device.label, "Last seen 1w ago", "Oldest change 1w ago", "1204 changes", "12 changes")
                .forEach { assertWhole(textNode(it)) }
            assertTrue(
                textNode("1204 changes").boundsInRoot.top >= textNode("Oldest change 1w ago").boundsInRoot.bottom,
            )
        }
        withScreen(syncState(listOf(laptop))) {
            assertTrue(textNode("12 changes").boundsInRoot.left >= textNode("MacBook Air").boundsInRoot.right)
        }
    }

    @Test
    fun `only limit notices with a destination open from the row and keyboard`() {
        var opens = 0
        val limit = syncWaiting.copy(
            key = "limit",
            title = "Daily limit reached for Ann",
            text = "Resets at midnight UTC.",
            count = null,
            onShowLimits = { opens++ },
        )
        val other = limit.copy(key = "other", title = "Daily limit reached for Alex", onShowLimits = null)
        val state = syncState(listOf(phone), listOf(syncWaiting, other, limit))
        withScreen(state, width = 360, height = 700, fontScale = 2f) {
            val unavailable = nodeWithText(other.title)
            assertEquals(listOf(other.title, other.text), unavailable.texts())
            assertFalse(SemanticsActions.OnClick in unavailable.config)
            val available = nodeWithText(limit.title)
            assertEquals(listOf(limit.title, limit.text, "Transfer limits"), available.texts())
            assertEquals("Transfer limits", available.config[SemanticsActions.OnClick].label)
            repeat(MAX_TABS) { if ("Transfer limits" !in focusedTexts()) press(Key.Tab) }
            advanceTimeBy(500)
            assertTrue("Transfer limits" in focusedTexts())
            assertTrue(nodeWithText(limit.title).boundsInRoot.height >= 48f)
            assertWhole(textNode("Transfer limits"))
            press(Key.Enter)
            assertEquals(1, opens)
            clickText(limit.title)
            assertEquals(2, opens)
        }
    }

    @Test
    fun `the rows are not wider than the content of the other screens`() {
        withScreen(syncState(listOf(phone)), width = 1100) {
            listOf("Pixel 9", "Relay server", "OTHER DEVICES").forEach { text ->
                assertTrue(nodeWithText(text).boundsInRoot.right <= 768f, text)
            }
        }
    }

    @Test
    fun `the keyboard gets past a list that does not fit the window`() {
        val devices = (1..40).map { syncDevice("Device $it", statusText = "Never connected") }
        withScreen(syncState(devices), height = 700) {
            repeat(MAX_TABS) { if ("Relay server" !in focusedTexts()) press(Key.Tab) }
            assertEquals("Relay server", focusedTexts().firstOrNull())
        }
    }

    private companion object {
        const val MAX_TABS = 4
    }
}

class NativeDeviceWarningScreenTest {
    @Test
    fun aBlockedPeerReadsAsOneActionWithItsWarningAndQueue() {
        val now = Clock.System.now()
        val laptop = syncDevice("MacBook Air", changes = "12 changes", oldest = now - 3.hours)
        val phone = syncDevice("Pixel 9", connected = true, statusText = "Connected now")
        var opened = false
        val warning = "Sync versions didn’t match"
        val device = laptop.device.copy(
            health = KeyguardDevicesState.Health.WARNING,
            statusText = warning,
            lastSeen = null,
            details = FlatItemAction(title = TextHolder.Value("Details"), onClick = { opened = true }),
        )
        val state = syncState(listOf(laptop.copy(device = device), phone))
        val blocked = state.copy(
            title = "Waiting to send",
            route = state.route.copy(peersNeedAttention = true),
        )
        withScreen(blocked, width = 360, fontScale = 2f) {
            val row = nodeWithText(device.label)
            assertEquals(listOf(device.label, warning, "Oldest change 3h ago", "12 changes"), row.texts())
            assertEquals("Device details", row.config[SemanticsActions.OnClick].label)
            assertWhole(textNode(warning))
            assertWhole(textNode("12 changes"))
            clickText(warning)
            assertTrue(opened)
        }
    }
}

private fun withScreen(
    state: NativeAccountSyncState,
    width: Int = 412,
    height: Int = 2_400,
    fontScale: Float = 1f,
    test: ImageComposeScene.() -> Unit,
) = SwingUtilities.invokeAndWait {
    keyboardScene(width, height, Density(1f, fontScale)) {
        WizardPreview { NativeAccountSyncContent(Loadable.Ok(state)) }
    }.use { scene ->
        scene.draw()
        scene.test()
    }
}
