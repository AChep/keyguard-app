@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.auth.nativeaccount.activity.NativeActivityContent
import com.artemchep.keyguard.feature.auth.nativeaccount.activity.NativeActivityState
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceCompatibility
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsContent
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeDeviceDetailsState
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeTransferState
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.NativeStorageContent
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.NativeStorageState
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.nativeStorageSize
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncState
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_device_formats
import com.artemchep.keyguard.res.native_device_profiles
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickMenuOption
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.textLayout
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeAccountDetailsSceneTest {
    @Test
    fun eventsReadAsOneUnderADateHeading() {
        val row = NativeActivityState.Row(
            id = "1",
            actor = "Ann",
            time = "09:58",
            description = "Added Pixel",
            icon = Icons.Outlined.Devices,
            avatar = NativePersonAvatar("AN", "ann"),
        )
        val day = NativeActivityState.Day("Today", listOf(row))
        var more = false
        withScene({ NativeActivityContent(NativeActivityState.Content(listOf(day)) { more = true }) }) {
            assertTrue(SemanticsProperties.Heading in nodeWithText("TODAY").config)
            assertEquals(listOf(row.actor, row.time, row.description), nodeWithText(row.actor).texts())
            clickText("Show earlier activity")
            assertTrue(more)
        }
    }

    @Test
    fun enlargedActivityTimesFollowTheActorAndKeepTheirLocalReadingOrder() {
        val row = NativeActivityState.Row("1", "Ann", "9:57 AM", "Added Pixel", Icons.Outlined.Devices)
        val day = NativeActivityState.Day("Today", listOf(row))
        withScene(
            content = {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    Box(Modifier.width(360.dp)) { NativeActivityContent(NativeActivityState.Content(listOf(day))) }
                }
            },
            layoutDirection = LayoutDirection.Rtl,
        ) {
            val time = textNode(row.time)
            assertTrue(textNode(row.actor).boundsInRoot.bottom <= time.boundsInRoot.top)
            val layout = time.textLayout()
            assertTrue(layout.getBoundingBox(0).left < layout.getBoundingBox(row.time.lastIndex).left)
        }
    }

    @Test
    fun failedScreensHaveAnExplicitRetryButton() {
        var retries = 0
        val retry: () -> Unit = { retries++ }
        withScene({ NativeActivityContent(NativeActivityState.Failed(retry)) }) { clickText("Retry") }
        withScene({ NativeDeviceDetailsContent(NativeDeviceDetailsState.Failed(retry)) }) { clickText("Retry") }
        withScene({ NativeStorageContent(NativeStorageState.Failed(retry)) }) { clickText("Retry") }
        assertEquals(3, retries)
    }

    @Test
    fun groupedIdFollowsHistoryAndStillCopiesTheRawId() {
        val id = "0123456789abcdef".repeat(4)
        var copied = ""
        val state = NativeDeviceDetailsState.Content(
            name = "Pixel",
            platform = "android",
            subtitle = "Ann",
            status = "No live connection",
            health = KeyguardDevicesState.Health.OK,
            id = id,
            copyId = { copied = id },
            history = emptyList(),
            connection = NativeDeviceDetailsState.Connection(
                lastContact = "Today",
                transport = null,
                summary = NativeTransferState.Summary(3, null, true),
                waiting = emptyList(),
                onShowSending = {},
                usage = null,
                onShowLimits = null,
            ),
            compatibility = emptyList(),
        )
        withScene({ NativeDeviceDetailsContent(state) }, layoutDirection = LayoutDirection.Rtl) {
            val contact = nodeWithText("Last contact")
            val identity = nodeWithText("Device ID")
            assertEquals(listOf("Last contact", "Today"), contact.texts())
            val queue = nodeWithText("Waiting to send")
            assertEquals(listOf("Waiting to send", "3 changes", "Includes a removal"), queue.texts())
            assertTrue(contact.boundsInRoot.bottom <= queue.boundsInRoot.top)
            assertTrue(queue.boundsInRoot.bottom < identity.boundsInRoot.top)
            assertEquals(id.chunked(8).joinToString(" ", "\u2066", "\u2069"), identity.texts().last())
            assertEquals("Copy ID", identity.config[SemanticsActions.OnClick].label)
            clickText("Device ID")
            assertEquals(id, copied)
        }
    }

    @Test
    fun compatibilityKeepsColumnsAlignedAndStacksTheWholeTableAtLargeScale() {
        val rows = listOf(
            NativeDeviceDetailsState.Row(Res.string.native_device_formats, "1, 2"),
            NativeDeviceDetailsState.Row(Res.string.native_device_profiles, "3"),
        )
        for (scale in listOf(1f, 2f)) {
            withScene({
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    Box(Modifier.width(360.dp)) { NativeDeviceCompatibility(rows) }
                }
            }) {
                val formats = textNode("Vault format versions").boundsInRoot
                val profiles = textNode("Session profile IDs").boundsInRoot
                val first = textNode("1, 2").boundsInRoot
                val second = textNode("3").boundsInRoot
                assertEquals(listOf("Session profile IDs", "3"), nodeWithText("3").texts())
                assertEquals(formats.left, profiles.left)
                assertEquals(first.left, second.left)
                if (scale == 1f) {
                    assertTrue(formats.right < first.left)
                    assertEquals(formats.top, first.top)
                    assertEquals(profiles.top, second.top)
                } else {
                    assertEquals(formats.left, first.left)
                    assertTrue(formats.bottom <= first.top)
                    assertTrue(profiles.bottom <= second.top)
                }
            }
        }
    }

    @Test
    fun fileActionsAnnounceAndOpenTheRightDestination() {
        var viewed = 0
        var cleared = false
        val size = nativeStorageSize(1200)
        val part = NativeAccountSyncState.Segment(NativeAccountSyncState.StorageKind.Files, 1200, "Files", size)
        val state = NativeStorageState.Content(
            usage = NativeAccountSyncState.Storage(size, persistentListOf(part), null),
            downloads = NativeAttachmentDownloads.OnDemand,
            choose = null,
            cache = size,
            clear = {},
            files = listOf(
                NativeStorageState.File("1", "A.pdf", "2 KiB", "Offline", "Insurance", { viewed++ }, null),
                NativeStorageState.File("2", "B.pdf", "1 KiB", "Cached", "Travel", { viewed++ }, { cleared = true }),
            ),
            more = null,
        )
        withScene({ NativeStorageContent(state) }) {
            assertEquals(textNode("2 KiB").boundsInRoot.right, textNode("1 KiB").boundsInRoot.right)
            assertEquals("View parent item", nodeWithText("A.pdf").config[SemanticsActions.OnClick].label)
            assertEquals("View parent item", nodeWithText("B.pdf").config[SemanticsActions.OnClick].label)
            clickText("A.pdf")
            clickText("B.pdf")
            assertEquals(2, viewed)
            val options = nodeWithDescription("Options for B.pdf")
            assertTrue(options.config[SemanticsActions.OnClick].action!!.invoke())
            advanceTimeBy(300)
            clickMenuOption("Clear temporary copy")
            assertTrue(cleared)
            assertEquals(2, viewed)
        }
    }

    @Test
    fun downloadLimitAndFileSizesUseTheSameUnbrokenUnits() {
        val bytes = NativeAttachmentDownloads.UpTo4MiB.maxBytes
        val size = nativeStorageSize(bytes)
        assertEquals("\u20664\u00a0MiB\u2069", size)
        assertEquals("\u20661.5\u00a0KiB\u2069", nativeStorageSize(1536))
        val part = NativeAccountSyncState.Segment(NativeAccountSyncState.StorageKind.Files, bytes, "Files", size)
        var selected = NativeAttachmentDownloads.UpTo4MiB
        val state = NativeStorageState.Content(
            usage = NativeAccountSyncState.Storage(size, persistentListOf(part), null),
            downloads = selected,
            choose = { selected = it },
            cache = null,
            clear = null,
            files = emptyList(),
            more = null,
        )
        withScene({ NativeStorageContent(state) }, layoutDirection = LayoutDirection.Rtl) {
            assertEquals("Options", nodeWithText("Up to $size").config[SemanticsActions.OnClick].label)
            clickText("Up to $size")
            advanceTimeBy(300)
            clickMenuOption("\u2068On demand only\u2069")
            assertEquals(NativeAttachmentDownloads.OnDemand, selected)
        }
    }
}
