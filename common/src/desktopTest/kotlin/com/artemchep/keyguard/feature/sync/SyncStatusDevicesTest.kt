@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeSyncDevice
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.focus.arrowKeyFocusNavigation
import com.artemchep.keyguard.ui.focusedNodeOrNull
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.mouseClick
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The list of a vault's other devices, which the arrow of its row in the sync popup opens. */
@Suppress("TooManyFunctions") // The cases, and what they share.
class SyncStatusDevicesTest {
    private val laptop = device("MacBook Air", lastSeen = Clock.System.now() - 2.days, changes = "12 changes")
    private val phone = device("Pixel 9", statusText = "Connected now")
    private val guest = device("Sam, ThinkPad", statusText = "Never connected")
    private val waiting = "12 changes waiting for MacBook Air"
    private val opened = mutableListOf<String>()

    @Test
    fun `the arrow opens and closes the list and the rest of the row opens the account`() {
        withPopup(vault("Family"), vault("Work")) {
            // Closed at first, though changes wait.
            assertNull(nodeWithTextOrNull("Pixel 9"))
            val row = nodeWithText("Family").texts()
            assertEquals(listOf("Family", waiting), row)

            mouseClick(arrow("Expand Family").boundsInRoot.center)
            advanceTimeBy(SETTLE_MS)
            assertEquals(emptyList(), opened)
            nodeWithText("Pixel 9")
            assertEquals(row, nodeWithText("Family").texts())
            // Of this account only.
            arrow("Expand Work")

            mouseClick(arrow("Collapse Family").boundsInRoot.center)
            advanceTimeBy(SETTLE_MS)
            assertNull(nodeWithTextOrNull("Pixel 9"))
            assertEquals(emptyList(), opened)

            clickText("Family")
            advanceTimeBy(SETTLE_MS)
            assertEquals(listOf("Family"), opened)
            assertNull(nodeWithTextOrNull("Pixel 9"))
        }
    }

    @Test
    fun `each device reads out as one item that does nothing`() {
        withPopup(vault("Family")) {
            toggle("Expand Family")
            val rows = listOf(
                listOf("MacBook Air", "Last seen 2d ago", "12 changes"),
                listOf("Pixel 9", "Connected now"),
                listOf("Sam, ThinkPad", "Never connected"),
            )
            rows.forEach { texts ->
                val node = nodeWithText(texts.first())
                assertEquals(texts, node.texts())
                assertNull(node.config.getOrNull(SemanticsActions.OnClick))
                assertFalse(SemanticsProperties.Disabled in node.config)
            }
            val tops = rows.map { nodeWithText(it.first()).top }
            assertEquals(tops.sorted(), tops)
            assertNull(nodeWithTextOrNull("Show all"))
        }
    }

    @Test
    fun `show all is under the devices where there are more`() {
        withPopup(vault("Family", onShowAll = { opened += "all of Family" })) {
            assertNull(nodeWithTextOrNull("Show all"))
            toggle("Expand Family")
            assertTrue(nodeWithText("Show all").top >= nodeWithText("Sam, ThinkPad").boundsInRoot.bottom)
            clickText("Show all")
            assertEquals(listOf("all of Family"), opened)
        }
    }

    @Test
    fun `the arrow is a button that says what it does`() {
        withPopup(vault("Family")) {
            val closed = arrow("Expand Family")
            assertEquals(Role.Button, closed.config.getOrNull(SemanticsProperties.Role))
            assertNull(closed.config.getOrNull(SemanticsActions.Collapse))
            assertTrue(closed.boundsInRoot.width >= 48f && closed.boundsInRoot.height >= 48f)

            assertTrue(assertNotNull(closed.config.getOrNull(SemanticsActions.Expand)?.action).invoke())
            advanceTimeBy(SETTLE_MS)
            val open = arrow("Collapse Family")
            assertNull(open.config.getOrNull(SemanticsActions.Expand))
            assertTrue(assertNotNull(open.config.getOrNull(SemanticsActions.Collapse)?.action).invoke())
            advanceTimeBy(SETTLE_MS)
            arrow("Expand Family")
            assertEquals(emptyList(), opened)
        }
    }

    @Test
    fun `the arrow works from the keyboard and keeps the focus`() {
        withPopup(vault("Family")) {
            repeat(MAX_TABS) { if (focusedNodeOrNull()?.name != "Family") press(Key.Tab) }
            assertEquals("Family", focusedNodeOrNull()?.name)
            press(Key.Tab)
            assertEquals("Expand Family", focusedNodeOrNull()?.description)
            press(Key.Enter)
            advanceTimeBy(SETTLE_MS)
            nodeWithText("Pixel 9")
            assertEquals("Collapse Family", focusedNodeOrNull()?.description)
            press(Key.Spacebar)
            advanceTimeBy(SETTLE_MS)
            assertNull(nodeWithTextOrNull("Pixel 9"))
            assertEquals(emptyList(), opened)
        }
    }

    @Test
    fun `the arrow keys go between the row and its arrow`() {
        withScene({
            Box(Modifier.arrowKeyFocusNavigation()) { SyncStatusAccountItem(vault("Family")) }
        }) {
            press(Key.Tab)
            assertEquals("Family", focusedNodeOrNull()?.name)
            press(Key.DirectionRight)
            assertEquals("Expand Family", focusedNodeOrNull()?.description)
            press(Key.DirectionLeft)
            assertEquals("Family", focusedNodeOrNull()?.name)
        }
    }

    @Test
    fun `the rows under a list move with it, not over it`() {
        withPopup(vault("Family"), account("Personal", null)) {
            fun gap() = nodeWithText("Personal").top - nodeWithText("Family").boundsInRoot.bottom
            val closed = gap()

            fun checkFrames(description: String) {
                mouseClick(arrow(description).boundsInRoot.center)
                repeat(FRAMES) {
                    advanceTimeBy(FRAME_MS)
                    val last = nodeWithTextOrNull("MacBook Air")?.boundsInRoot ?: return@repeat
                    assertTrue(nodeWithText("Personal").top >= last.bottom, "$description, frame $it")
                }
            }

            checkFrames("Expand Family")
            assertTrue(gap() > closed + 100f)
            checkFrames("Collapse Family")
            assertEquals(closed, gap())
        }
    }

    @Test
    fun `a row without devices to list has no arrow, and its status stays at the end`() {
        val row = SyncStatusState.Native("In sync", "Connected to Pixel 9", null)
        withScene({ Box { SyncStatusAccountItem(account("Family", row), Modifier.width(412.dp)) } }) {
            assertEquals(listOf(listOf("Family", "Connected to Pixel 9", "In sync")), mergedNodes().texts())
            // The card's margin, then its padding.
            assertEquals(412f - 16f - 16f, textNode("In sync").boundsInRoot.right)
        }
    }

    @Test
    fun `a failed vault keeps its texts whole beside the arrow at any width and size`() {
        val failed = DSyncStatus.Account.Status.FAILED
        val texts = listOf("Family photos", "Connected to Pixel 9", "Sync failed")

        fun checkRow(
            width: Int,
            fontScale: Float,
            below: Boolean,
        ) = withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box {
                    val native = native().copy(text = texts[1])
                    SyncStatusAccountItem(account(texts[0], native, failed), Modifier.width(width.dp))
                }
            }
        }) {
            assertEquals(texts, nodeWithText(texts[0]).texts())
            texts.forEach { assertWhole(textNode(it)) }
            val line = textNode(texts[1]).boundsInRoot
            val status = textNode(texts[2]).boundsInRoot
            assertEquals(below, status.top >= line.bottom, "$width x $fontScale: $line, $status")
            assertEquals(!below, status.left >= line.right, "$width x $fontScale: $line, $status")
            assertTrue(status.right <= arrow("Expand ${texts[0]}").boundsInRoot.left)
        }
        checkRow(width = 360, fontScale = 1.6f, below = true)
        checkRow(width = 360, fontScale = 1f, below = true)
        checkRow(width = 412, fontScale = 1f, below = false)
        checkRow(width = 900, fontScale = 1.6f, below = false)
    }

    @Test
    fun `the arrow cuts nothing that fits without it`() {
        val name = "Family passwords"
        val line = "12 changes waiting for the MacBook Pro 16 in the studio"
        val row = SyncStatusState.Native(null, line, null)
        listOf(row, row.copy(devices = native().devices)).forEach { native ->
            withScene({
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                    Box { SyncStatusAccountItem(account(name, native), Modifier.width(360.dp)) }
                }
            }) {
                assertWhole(textNode(name))
                assertWhole(textNode(line))
            }
        }
    }

    @Test
    fun `a device keeps its texts whole on a narrow window with large text`() {
        val long = device("Samantha, Studio workstation under the desk", statusText = "Connected now")
        val row = native().copy(devices = persistentListOf(laptop, long, guest))
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                Box { SyncStatusAccountItem(account("Family", row), Modifier.width(360.dp), expanded = true) }
            }
        }) {
            listOf(laptop, long, guest).forEach { assertWhole(textNode(it.device.label)) }
            listOf("Last seen 2d ago", "12 changes", "Connected now", "Never connected")
                .forEach { assertWhole(textNode(it)) }
        }
    }

    @Test
    fun `the count goes under a device whose name it would split`() {
        val desktop = device("DESKTOP4F9K2LQ", statusText = "Connected now", changes = "1 change")
        val row = native().copy(devices = persistentListOf(desktop, phone))
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                Box { SyncStatusAccountItem(account("Family", row), Modifier.width(360.dp), expanded = true) }
            }
        }) {
            assertWhole(textNode("DESKTOP4F9K2LQ"))
            assertTrue(textNode("1 change").top >= textNode("DESKTOP4F9K2LQ").boundsInRoot.bottom)
        }
    }

    @Test
    fun `a list stays open while its row is scrolled away, and until the popup closes`() {
        val vaults = (1..12).map { vault("Vault $it") }.toTypedArray()
        var shown by mutableStateOf(true)
        withPopup(*vaults, shown = { shown }) {
            toggle("Expand Vault 1")
            nodeWithText("Pixel 9")
            // The row with the focus does not go away.
            toggle("Expand Vault 2")
            toggle("Collapse Vault 2")
            scrollBy(5_000f)
            assertNull(nodeWithTextOrNull("Vault 1"))
            assertNull(nodeWithTextOrNull("Pixel 9"))
            scrollBy(-5_000f)
            nodeWithText("Pixel 9")
            arrow("Collapse Vault 1")

            shown = false
            advanceTimeBy(SETTLE_MS)
            assertNull(nodeWithTextOrNull("Vault 1"))
            shown = true
            advanceTimeBy(SETTLE_MS)
            arrow("Expand Vault 1")
        }
    }

    @Test
    fun `a list stays open after a rotation`() {
        val registry = SaveableStateRegistry(restoredValues = null) { true }
        var saved = emptyMap<String, List<Any?>>()
        withPopup(vault("Family"), vault("Work"), registry = registry) {
            toggle("Expand Family")
            saved = registry.performSave()
        }
        withPopup(vault("Family"), vault("Work"), registry = SaveableStateRegistry(saved) { true }) {
            nodeWithText("Pixel 9")
            arrow("Collapse Family")
            arrow("Expand Work")
        }
    }

    @Test
    fun `the popover grows up from the rail, its bottom still at the anchor`() {
        val anchor = IntRect(left = 4, top = 580, right = 84, bottom = 680)
        withPopup(vault("Family"), account("Personal", null), anchor = anchor) {
            val header = nodeWithText("Up to date").top
            val last = nodeWithText("Personal").boundsInRoot
            toggle("Expand Family")
            assertEquals(last, nodeWithText("Personal").boundsInRoot)
            assertTrue(nodeWithText("Up to date").top < header)
            toggle("Collapse Family")
            assertEquals(header, nodeWithText("Up to date").top)
        }
    }

    @Test
    fun `a list that does not fit scrolls into view as it opens`() {
        val anchor = IntRect(left = 4, top = 580, right = 84, bottom = 680)
        val vaults = (1..10).map { vault("Vault $it") }.toTypedArray()
        withPopup(*vaults, anchor = anchor) {
            scrollBy(5_000f)
            val top = nodeWithText("Vault 10").top
            mouseClick(arrow("Expand Vault 10").boundsInRoot.center)
            advanceTimeBy(FRAME_MS * 12)
            assertTrue(nodeWithText("Vault 10").top < top - 40f)
            advanceTimeBy(SETTLE_MS)
            val bottom = nodeWithText("Sam, ThinkPad")
            // All of it, not only what the popover does not cut off.
            assertEquals(bottom.size.height.toFloat(), bottom.boundsInRoot.height)
            assertTrue(bottom.boundsInRoot.bottom <= anchor.bottom)
            nodeWithText("Vault 10")
        }
    }

    private fun withPopup(
        vararg accounts: SyncStatusState.Account,
        anchor: IntRect? = null,
        shown: () -> Boolean = { true },
        registry: SaveableStateRegistry? = null,
        test: ImageComposeScene.() -> Unit,
    ) {
        val content = @Composable {
            if (shown()) {
                SyncStatusScreen(
                    args = SyncStatusRoute.Args(SyncStatusRoute.Presentation.POPOVER, anchor),
                    loadableState = Loadable.Ok(state(accounts.toList())),
                )
            }
        }
        withScene({
            Column {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry, content = content)
            }
        }) {
            advanceTimeBy(SETTLE_MS)
            test()
        }
    }

    private fun ImageComposeScene.toggle(description: String) {
        mouseClick(arrow(description).boundsInRoot.center)
        advanceTimeBy(SETTLE_MS)
    }

    private fun ImageComposeScene.scrollBy(y: Float) {
        val list = mergedNodes().single { SemanticsActions.ScrollBy in it.config }
        assertNotNull(list.config[SemanticsActions.ScrollBy].action).invoke(0f, y)
        advanceTimeBy(SETTLE_MS)
    }

    private fun ImageComposeScene.arrow(description: String): SemanticsNode =
        assertNotNull(mergedNodes().firstOrNull { it.description == description }, "No $description")

    private val SemanticsNode.top: Float get() = boundsInRoot.top

    private val SemanticsNode.name: String? get() = texts().firstOrNull()

    private val SemanticsNode.description: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

    private fun List<SemanticsNode>.texts(): List<List<String>> = map { it.texts() }.filter { it.isNotEmpty() }

    private fun native(onShowAll: (() -> Unit)? = null) = SyncStatusState.Native(
        title = null,
        text = waiting,
        lastExchangeAt = null,
        devices = persistentListOf(laptop, phone, guest),
        onShowAll = onShowAll,
    )

    private fun vault(
        title: String,
        onShowAll: (() -> Unit)? = null,
    ) = account(title, native(onShowAll))

    private fun account(
        title: String,
        native: SyncStatusState.Native?,
        status: DSyncStatus.Account.Status = DSyncStatus.Account.Status.UP_TO_DATE,
    ) = SyncStatusState.Account(
        key = title,
        type = AccountType.NATIVE,
        title = title,
        host = "Private vault",
        status = status,
        lastSyncTimestamp = null,
        onClick = { opened += title },
        native = native,
    )

    private fun device(
        label: String,
        statusText: String? = null,
        lastSeen: Instant? = null,
        changes: String? = null,
    ) = NativeSyncDevice(
        device = KeyguardDevicesState.Device(
            id = label,
            label = label,
            platform = "linux",
            fingerprint = null,
            isThisDevice = false,
            addedText = null,
            health = KeyguardDevicesState.Health.NEUTRAL,
            statusText = statusText,
            lastSeen = lastSeen?.let { KeyguardDevicesState.LastSeen(at = it, transportText = null) },
            onRemove = null,
            dropdown = persistentListOf(),
        ),
        changes = changes,
        oldest = lastSeen.takeIf { changes != null },
    )

    private fun state(accounts: List<SyncStatusState.Account>) = SyncStatusState(
        status = DSyncStatus.State.UP_TO_DATE,
        lastSyncTimestamp = null,
        exchange = DSyncStatus.Exchange.Connected,
        problemCount = 0,
        pendingCount = 0,
        syncingAccountCount = 0,
        upload = null,
        issues = persistentListOf(),
        accounts = accounts.toImmutableList(),
        onSyncAll = {},
        onClose = {},
    )

    private companion object {
        /** Longer than the list takes to open and to scroll into view. */
        const val SETTLE_MS = 2_000L

        const val FRAME_MS = 16L

        const val FRAMES = 60

        const val MAX_TABS = 6
    }
}
