@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.textLayout
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.withScene
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val PHONE = 390
private const val NARROW = 320
private const val WIDE = 900

/** The room above and under the route, to see where it ends. */
private const val GUTTER = 16

/** The heights of the route as a line and as a triangle, in pixels at a density of 1. */
private const val LINE_HEIGHT = 148
private const val TRIANGLE_HEIGHT = 244

/** The sides of a triangle stay clear of the names: nothing is drawn this close to them. */
private const val CLEAR_SIDE = 12

/** The fewest pixels a route covers, in pixels at a density of 1: those of its smallest node. */
private const val MIN_DRAWN = 40 * 40

/**
 * Where the route puts its nodes, in pixels at a density of 1, as [KeyguardSyncRoute] does: the
 * middle of the nodes of the line, and of the relay and of the foot of the triangle, from the top.
 */
private const val LINE_NODE_Y = 56f
private const val TRIANGLE_RELAY_Y = 76f
private const val TRIANGLE_FOOT_Y = 152f
private const val SIDE_RATIO = 0.33f
private const val MAX_SIDE = 152f

/**
 * How far from the middle of a node a link is clear of it: this device and the relay, the stack of
 * the other devices, and the echoes of the relay of the line while a sync runs.
 */
private const val NODE_CLEAR = 32f
private const val PEERS_CLEAR = 46f
private const val ECHO_CLEAR = 50f

/** How far from its line a link draws, as it waves while a sync runs. */
private const val LINK_REACH = 5f

/** The fewest pixels each link covers clear of its nodes, dashed or not. */
private const val MIN_LINK = 8

private val OK = KeyguardDevicesState.Health.OK
private val ERROR = KeyguardDevicesState.Health.ERROR

/** A vault of yours on a phone, the relay and two other devices, syncing. */
private val SYNCING = KeyguardSyncRouteState(
    thisPlatform = "android",
    thisLabel = "Pixel 9",
    relayLabel = "Keyguard relay",
    relayHealth = OK,
    peerPlatforms = persistentListOf("android", "windows"),
    peersLabel = "Your other devices",
    peersHealth = OK,
    sending = false,
    sendingToPeers = false,
    receiving = false,
    busy = true,
)

/** The same, where the relay is down. */
private val RELAY_DOWN = SYNCING.copy(relayHealth = ERROR, peersHealth = ERROR)

/** The same, with no other devices: a node to add one. */
private val NO_PEERS = SYNCING.copy(peerPlatforms = persistentListOf(), peersLabel = "Add a device")

/** The same, where the devices also connect directly: a triangle. */
private val DIRECT = SYNCING.copy(directHealth = OK)

/**
 * The route as one line, as the sync screen draws it, and as a triangle, as the guide draws it, mid
 * way through the motion, saved to `build/reports/sync-route`.
 */
class KeyguardSyncRouteRenderTest {
    @Test
    fun aLongRelayNameKeepsBothDeviceLabelsVisible() {
        val state = RELAY_DOWN.copy(
            relayLabel = "custom-relay.with-a-long-hostname.example.com",
            peersLabel = "2 devices",
        )
        withScene({ KeyguardSyncRoute(state, Modifier.width(360.dp)) }) {
            assertWhole(textNode(state.thisLabel))
            assertWhole(textNode(state.peersLabel))
            val label = textNode(state.relayLabel).textLayout()
            assertEquals(1, label.lineCount)
            assertTrue(label.isLineEllipsized(0))
        }
    }

    @Test
    fun `the route without a direct link draws as one line`() {
        renderRoute(RouteVariant("line-390", SYNCING))
        renderRoute(RouteVariant("line-390-sending", SYNCING.copy(busy = false, sending = true)))
        renderRoute(RouteVariant("line-320-relay-down", RELAY_DOWN, width = NARROW))
        renderRoute(RouteVariant("line-390-add", NO_PEERS))
        renderRoute(RouteVariant("line-900-dark", SYNCING, width = WIDE, dark = true))
        renderRoute(RouteVariant("line-390-large-rtl", SYNCING, fontScale = 1.6f, rtl = true))
    }

    @Test
    fun `the route with a direct link draws as a triangle, its names clear of the sides`() {
        val shared = DIRECT.copy(
            peerPlatforms = persistentListOf("ios", "android", "macos"),
            peersLabel = "People you share with",
        )
        listOf(
            RouteVariant("triangle-320", DIRECT, width = NARROW),
            RouteVariant("triangle-390", DIRECT),
            RouteVariant("triangle-900", DIRECT, width = WIDE),
            RouteVariant("triangle-390-dark", DIRECT, dark = true),
            RouteVariant("triangle-390-large-rtl", DIRECT, fontScale = 1.6f, rtl = true),
            RouteVariant("triangle-390-relay-down", RELAY_DOWN.copy(directHealth = OK)),
            RouteVariant("triangle-390-add", NO_PEERS.copy(directHealth = OK)),
            RouteVariant("triangle-320-shared", shared, width = NARROW),
            RouteVariant("triangle-320-shared-large-rtl", shared, width = NARROW, fontScale = 1.6f, rtl = true),
        ).forEach { variant ->
            renderRoute(variant) { image -> image.assertClearSides(variant.name) }
        }
    }
}

private class RouteVariant(
    val name: String,
    val state: KeyguardSyncRouteState,
    val width: Int = PHONE,
    val dark: Boolean = false,
    val fontScale: Float = 1f,
    val rtl: Boolean = false,
) {
    val height = GUTTER * 2 + if (state.directHealth != null) TRIANGLE_HEIGHT else LINE_HEIGHT
}

/**
 * Draws the route of the [variant], mid way through a loop of its dots, saves it, checks that it
 * drew something, and runs [check] on it.
 */
private fun renderRoute(
    variant: RouteVariant,
    check: (Image) -> Unit = {},
) {
    SwingUtilities.invokeAndWait {
        ImageComposeScene(
            width = variant.width,
            height = variant.height,
            density = Density(1f, variant.fontScale),
            layoutDirection = if (variant.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            WizardPreview(dark = variant.dark) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = GUTTER.dp),
                ) {
                    KeyguardSyncRoute(
                        state = variant.state,
                    )
                }
            }
        }.use { scene ->
            scene.render(0).close()
            scene.render(10_000_000_000).use { image ->
                val folder = File("build/reports/sync-route").apply { mkdirs() }
                image.encodeToData(EncodedImageFormat.PNG)!!.use { data ->
                    File(folder, "${variant.name}.png").writeBytes(data.bytes)
                }
                image.assertDrawn(variant.name)
                image.assertLinked(variant)
                check(image)
            }
        }
    }
}

/** At least [MIN_DRAWN] pixels differ from the background: the route is there. */
private fun Image.assertDrawn(name: String) {
    Bitmap.makeFromImage(this).use { bitmap ->
        val background = bitmap.getColor(0, 0)
        var drawn = 0
        for (x in 0 until width) {
            for (y in 0 until height) {
                if (bitmap.getColor(x, y) != background) drawn++
            }
        }
        assertTrue(drawn >= MIN_DRAWN, "$name: $drawn pixels drawn")
    }
}

/**
 * Each link of the route is drawn: the line's two hops, through the relay; the triangle's links to
 * the relay, and the direct one along its foot.
 */
private fun Image.assertLinked(variant: RouteVariant) {
    val middle = variant.width / 2f
    val side = min(variant.width * SIDE_RATIO, MAX_SIDE)
    val direct = variant.state.directHealth != null
    val relayY = GUTTER + if (direct) TRIANGLE_RELAY_Y else LINE_NODE_Y
    val footY = GUTTER + if (direct) TRIANGLE_FOOT_Y else LINE_NODE_Y
    val thisNode = Offset(middle - side, footY)
    val relayNode = Offset(middle, relayY)
    val peersNode = Offset(middle + side, footY)
    // The relay of the triangle does not echo.
    val relayClear = if (direct) NODE_CLEAR else ECHO_CLEAR
    Bitmap.makeFromImage(this).use { bitmap ->
        bitmap.assertLink("${variant.name}: to the relay", thisNode, NODE_CLEAR, relayNode, relayClear)
        bitmap.assertLink("${variant.name}: to the others", relayNode, relayClear, peersNode, PEERS_CLEAR)
        if (direct) {
            bitmap.assertLink("${variant.name}: direct", thisNode, NODE_CLEAR, peersNode, PEERS_CLEAR)
        }
    }
}

/**
 * At least [MIN_LINK] pixels within [LINK_REACH] of the line [from] one node [to] another differ
 * from the background, [fromClear] and [toClear] away from the middles of the nodes.
 */
private fun Bitmap.assertLink(
    name: String,
    from: Offset,
    fromClear: Float,
    to: Offset,
    toClear: Float,
) {
    val background = getColor(0, 0)
    val delta = to - from
    val length = delta.getDistance()
    val direction = delta / length
    val left = (min(from.x, to.x) - LINK_REACH).toInt().coerceAtLeast(0)
    val right = (maxOf(from.x, to.x) + LINK_REACH).toInt().coerceAtMost(width - 1)
    val top = (min(from.y, to.y) - LINK_REACH).toInt().coerceAtLeast(0)
    val bottom = (maxOf(from.y, to.y) + LINK_REACH).toInt().coerceAtMost(height - 1)
    var drawn = 0
    for (x in left..right) {
        for (y in top..bottom) {
            val point = Offset(x + 0.5f, y + 0.5f) - from
            val along = point.x * direction.x + point.y * direction.y
            val across = point.x * direction.y - point.y * direction.x
            val clear = along >= fromClear && along <= length - toClear
            if (clear && abs(across) <= LINK_REACH && getColor(x, y) != background) drawn++
        }
    }
    assertTrue(drawn >= MIN_LINK, "$name: $drawn pixels of the link drawn")
}

/** Nothing, not a name either, is drawn within [CLEAR_SIDE] pixels of either side. */
private fun Image.assertClearSides(name: String) {
    Bitmap.makeFromImage(this).use { bitmap ->
        val background = bitmap.getColor(0, 0)
        val columns = (0 until CLEAR_SIDE) + (width - CLEAR_SIDE until width)
        for (x in columns) {
            for (y in 0 until height) {
                assertEquals(background, bitmap.getColor(x, y), "$name: drawn at $x, $y")
            }
        }
    }
}
