@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.artemchep.keyguard.feature.auth.keyguard.pairing.LinkGeometry
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawLink
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawLinkDots
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawUnitPath
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairHalfDistancePx
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberLoop
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.auth.keyguard.pairing.toUnitPath
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_this_device
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.DropdownMinWidth
import com.artemchep.keyguard.ui.DropdownScope
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.text.AutoSizeText
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.theme.ok
import com.artemchep.keyguard.ui.theme.okContainer
import com.artemchep.keyguard.ui.theme.onOkContainer
import com.artemchep.keyguard.ui.theme.onWarningContainer
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.theme.warningContainer
import com.artemchep.keyguard.ui.util.HorizontalDivider
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** The size of a device on the mesh, and of its icon. */
private class MeshNodeSize(
    val node: Dp,
    val icon: Dp,
)

private val MeshCenterNode = MeshNodeSize(node = 68.dp, icon = 30.dp)

private val MeshPeerNode = MeshNodeSize(node = 50.dp, icon = 22.dp)

/** Both devices, while one peer sits beside this device. */
private val MeshPairNode = MeshNodeSize(node = 72.dp, icon = 32.dp)

private val MeshRadiusX = 148.dp

private val MeshRadiusY = 72.dp

/** A line of devices and the pairing stage occupy the same space. */
internal val MeshLineHeight = MeshPairNode.node + DeviceStatusGap * 2

private val MeshHeight = MeshRadiusY * 2 + MeshPeerNode.node + DeviceStatusGap * 2

private const val MESH_MAX_PEERS = 6

private const val MESH_RADIUS_X_RATIO = 0.36f

private const val MESH_WOBBLE = 0.07f

private const val MESH_EDGE = 0.46f

private const val FULL_TURN = 360f

/** How a device looks in the mesh, and on the route of a sync: its container, its icon, and its link. */
internal class MeshLook(
    val container: Color,
    val content: Color,
    val link: Color,
    /** `true` while the devices have a session: the link is solid and busy. */
    val live: Boolean,
)

@Composable
internal fun KeyguardDevicesState.Health?.meshLook(): MeshLook {
    val scheme = MaterialTheme.colorScheme
    return when (this) {
        KeyguardDevicesState.Health.OK -> MeshLook(scheme.okContainer, scheme.onOkContainer, scheme.ok, live = true)

        KeyguardDevicesState.Health.WARNING -> MeshLook(
            scheme.warningContainer,
            scheme.onWarningContainer,
            scheme.warning,
            live = true,
        )

        KeyguardDevicesState.Health.ERROR -> MeshLook(
            scheme.errorContainer,
            scheme.onErrorContainer,
            scheme.error,
            live = false,
        )

        KeyguardDevicesState.Health.NEUTRAL,
        null,
        -> MeshLook(
            scheme.surfaceContainerHighest,
            scheme.onSurfaceVariant,
            scheme.outline,
            live = false,
        )
    }
}

/**
 * The devices of a group as a mesh: this device, [thisLabel] on [thisPlatform], in the
 * middle, the [peers] around it. A link is solid and busy while the devices have a
 * session, and dashed while they have none. One peer sits beside this device, as on the
 * pairing stage. A click on a device opens a menu with its name and the actions of its
 * row; on this device, [thisDropdown], the actions of its section. Screen readers skip
 * the mesh: the list says and does the same.
 */
@Composable
internal fun KeyguardDevicesMesh(
    thisLabel: String,
    thisPlatform: String,
    thisDropdown: List<ContextItem>,
    peers: List<KeyguardDevicesState.Device>,
    modifier: Modifier = Modifier,
) {
    if (peers.isEmpty()) {
        KeyguardDevicesAloneDiagram(modifier)
        return
    }
    val shown = visibleMeshPeers(peers)
    val overflow = peers.size - shown.size
    val looks = meshLooks(shown, overflow)
    val clock = rememberMeshClock()
    val shapes = remember { MeshShapes() }
    val colors = MeshColors(
        thisContainer = MaterialTheme.colorScheme.primaryContainer,
        thisContent = MaterialTheme.colorScheme.onPrimaryContainer,
        mesh = MaterialTheme.colorScheme.outlineVariant,
    )

    val trim = meshBottomGap(looks.size)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(if (looks.size <= 2) MeshLineHeight else MeshHeight - trim)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val single = looks.size == 1
        val scene = MeshScene(
            count = looks.size,
            shown = shown.size,
            looks = looks,
            centerNode = if (single) MeshPairNode else MeshCenterNode,
            peerNode = if (single) MeshPairNode else MeshPeerNode,
            halfDistancePx = density.pairHalfDistancePx(constraints.maxWidth),
            radiusXPx = min(
                constraints.maxWidth * MESH_RADIUS_X_RATIO,
                with(density) { MeshRadiusX.toPx() },
            ),
            radiusYPx = with(density) { MeshRadiusY.toPx() },
            centerShiftPx = with(density) { trim.toPx() / 2f },
            clock = clock,
            shapes = shapes,
            colors = colors,
        )
        Canvas(Modifier.matchParentSize()) {
            drawMesh(scene)
        }
        KeyguardDevicesMeshNodes(
            scene = scene,
            thisDevice = MeshThisDevice(thisLabel, thisPlatform, thisDropdown),
            shown = shown,
            overflow = overflow,
        )
    }
}

/** Odd rings end between two peers. Trim that gap and shift the drawing and hit areas together. */
private fun meshBottomGap(count: Int): Dp = if (count > 2 && count % 2 != 0) {
    MeshRadiusY * (1f - cos(PI.toFloat() / count))
} else {
    0.dp
}

/** A connected device should not disappear into the overflow count. */
private fun visibleMeshPeers(peers: List<KeyguardDevicesState.Device>): List<KeyguardDevicesState.Device> {
    if (peers.size <= MESH_MAX_PEERS) return peers
    return peers.sortedByDescending {
        it.health == KeyguardDevicesState.Health.OK || it.health == KeyguardDevicesState.Health.WARNING
    }.take(MESH_MAX_PEERS - 1)
}

/** This device on the mesh: its name, its platform, and the actions of its section. */
private class MeshThisDevice(
    val label: String,
    val platform: String,
    val dropdown: List<ContextItem>,
)

/** The devices on the mesh, each with its menu, and a count of the rest. */
@Composable
private fun KeyguardDevicesMeshNodes(
    scene: MeshScene,
    thisDevice: MeshThisDevice,
    shown: List<KeyguardDevicesState.Device>,
    overflow: Int,
) {
    KeyguardDevicesMeshNode(
        offset = scene::thisOffset,
        rotation = scene::spinDegrees,
        outline = scene.shapes.thisOutline,
        size = scene.centerNode,
        icon = keyguardPlatformIcon(thisDevice.platform),
        tint = scene.colors.thisContent,
    ) {
        KeyguardDevicesMeshMenu(
            title = thisDevice.label,
            text = stringResource(Res.string.app_link_this_device),
            actions = thisDevice.dropdown,
        )
    }
    shown.forEachIndexed { index, device ->
        key(device.id) {
            KeyguardDevicesMeshNode(
                offset = { scene.peerOffset(index) },
                rotation = { -scene.spinDegrees() },
                outline = scene.shapes.peerOutline,
                size = scene.peerNode,
                icon = keyguardPlatformIcon(device.platform),
                tint = scene.looks[index].content,
            ) {
                KeyguardDevicesMeshMenu(
                    title = device.label,
                    text = keyguardDeviceStatusText(device),
                    fingerprint = device.fingerprint,
                    actions = device.meshActions,
                )
            }
        }
    }
    if (overflow > 0) {
        val label = MaterialTheme.typography.labelLarge
        AutoSizeText(
            modifier = Modifier
                .absoluteOffset { scene.peerOffset(scene.looks.lastIndex).round() }
                .size(scene.peerNode.node)
                .padding(6.dp),
            text = "+$overflow",
            maxLines = 1,
            alignment = Alignment.Center,
            maxTextSize = label.fontSize,
            style = label.copy(textDirection = TextDirection.Ltr),
            color = scene.looks.last().content,
        )
    }
}

/**
 * A device on the mesh; a click opens its [menu]. The click shows in the [outline] the
 * mesh draws the device with, turned by the [rotation] in degrees.
 */
@Suppress("LongParameterList") // The looks of a node.
@Composable
private fun KeyguardDevicesMeshNode(
    offset: () -> Offset,
    rotation: () -> Float,
    outline: Shape,
    size: MeshNodeSize,
    icon: ImageVector,
    tint: Color,
    menu: @Composable DropdownScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // The node drifts; its menu stays where it opened, so that
    // the popup window does not move with every frame.
    var anchor by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier = Modifier
            // The canvas uses physical coordinates in both layout directions.
            .absoluteOffset { offset().round() }
            .size(size.node),
        contentAlignment = Alignment.Center,
    ) {
        // Turns with the outline; the icon on top of it does not.
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    rotationZ = rotation()
                    shape = outline
                    clip = true
                }
                // Keyboard users reach the same menus through the named list rows.
                .focusProperties { canFocus = false }
                .clickable {
                    anchor = offset()
                    expanded = true
                },
        )
        Icon(
            modifier = Modifier
                .size(size.icon),
            imageVector = icon,
            contentDescription = null,
            tint = tint,
        )
    }
    Box(
        modifier = Modifier
            .absoluteOffset { anchor.round() }
            .size(size.node),
    ) {
        KeyguardDropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                expanded = false
            },
            content = menu,
        )
    }
}

/** The menu of a device on the mesh: its name, which the mesh does not show, then its [actions]. */
@Composable
private fun DropdownScope.KeyguardDevicesMeshMenu(
    title: String,
    text: String?,
    actions: List<ContextItem>,
    fingerprint: String? = null,
) {
    Column(
        modifier = Modifier
            .widthIn(max = DropdownMinWidth)
            .padding(
                horizontal = Dimens.horizontalPadding,
                vertical = 8.dp,
            ),
    ) {
        FlatItemTextContent(
            title = {
                Text(
                    text = title,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = if (fingerprint != null || text != null) {
                {
                    Column {
                        if (fingerprint != null) Text(fingerprint, fontFamily = monoFontFamily)
                        if (text != null) Text(text)
                    }
                }
            } else {
                null
            },
            compact = true,
        )
    }
    if (actions.isNotEmpty()) {
        HorizontalDivider(
            modifier = Modifier
                .padding(bottom = 4.dp),
        )
    }
    actions.forEach { action ->
        DropdownMenuItemFlat(
            action = action,
        )
    }
}

/** How each peer looks, with one more that stands for the [overflow]. */
@Composable
private fun meshLooks(
    shown: List<KeyguardDevicesState.Device>,
    overflow: Int,
): List<MeshLook> = shown.map { it.health.meshLook() } +
    List(if (overflow > 0) 1 else 0) { null.meshLook() }

/** The clocks of the mesh: the busy links, the drift of the peers and the spin of the shapes. */
private class MeshClock(
    val enabled: Boolean,
    val loop: State<Float>,
    val drift: State<Float>,
    val spin: State<Float>,
)

@Composable
private fun rememberMeshClock(): MeshClock {
    val motionEnabled = rememberMotionEnabled()
    return MeshClock(
        enabled = motionEnabled,
        loop = rememberLoop(MESH_LOOP_MILLIS, motionEnabled),
        drift = rememberLoop(MESH_DRIFT_MILLIS, motionEnabled),
        spin = rememberLoop(MESH_SPIN_MILLIS, motionEnabled),
    )
}

private class MeshColors(
    val thisContainer: Color,
    val thisContent: Color,
    val mesh: Color,
)

/** The unit outlines the mesh draws with. */
private class MeshShapes {
    val thisNode = MaterialShapes.Cookie9Sided.toUnitPath()
    val peerNode = MaterialShapes.Cookie7Sided.toUnitPath()
    val moreNode = MaterialShapes.Circle.toUnitPath()
    val linkPath = Path()

    /** [thisNode] and [peerNode] as shapes, that a click on a device shows. */
    val thisOutline = thisNode.toUnitShape()
    val peerOutline = peerNode.toUnitShape()

    /** Returns this outline in its unit square, see [toUnitPath], as a shape that fills its bounds. */
    private fun Path.toUnitShape(): Shape = GenericShape { size, _ ->
        addPath(this@toUnitShape)
        transform(
            Matrix().apply {
                scale(x = size.width, y = size.height)
            },
        )
    }
}

/**
 * Everything one frame of the mesh needs. Its values are read in the draw and layout
 * phases only, so the frames of the animation do not recompose.
 *
 * @param count the peers on the mesh, with the one that stands for the rest.
 * @param shown the peers that are devices; the one after them stands for the rest.
 */
private class MeshScene(
    val count: Int,
    val shown: Int,
    val looks: List<MeshLook>,
    val centerNode: MeshNodeSize,
    val peerNode: MeshNodeSize,
    val halfDistancePx: Float,
    val radiusXPx: Float,
    val radiusYPx: Float,
    val centerShiftPx: Float,
    val clock: MeshClock,
    val shapes: MeshShapes,
    val colors: MeshColors,
) {
    private val single get() = count == 1

    fun thisOffset(): Offset = if (single) Offset(-halfDistancePx, 0f) else Offset(0f, centerShiftPx)

    fun peerOffset(index: Int): Offset = when (count) {
        1 -> Offset(halfDistancePx, 0f)

        2 -> Offset(if (index == 0) -radiusXPx else radiusXPx, 0f)

        else -> {
            val turn = 2f * PI.toFloat()
            val wobble = MESH_WOBBLE * sin(turn * (clock.drift.value + index.toFloat() / count))
            val angle = -turn / 4f + turn * index / count + wobble
            Offset(cos(angle) * radiusXPx, sin(angle) * radiusYPx + centerShiftPx)
        }
    }

    fun spinDegrees() = clock.spin.value * FULL_TURN
}

private fun DrawScope.drawMesh(scene: MeshScene) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val me = center + scene.thisOffset()
    // Every device syncs with every other one.
    if (scene.count > 2) {
        repeat(scene.count) { i ->
            drawLine(
                color = scene.colors.mesh,
                start = center + scene.peerOffset(i),
                end = center + scene.peerOffset((i + 1) % scene.count),
                strokeWidth = 1.dp.toPx(),
            )
        }
    }
    repeat(scene.count) { i ->
        drawMeshLink(scene, me, center + scene.peerOffset(i), i)
    }
    repeat(scene.count) { i ->
        val more = i >= scene.shown
        drawUnitPath(
            path = if (more) scene.shapes.moreNode else scene.shapes.peerNode,
            center = center + scene.peerOffset(i),
            size = scene.peerNode.node.toPx(),
            color = scene.looks[i].container,
            rotation = if (more) 0f else -scene.spinDegrees(),
        )
    }
    drawUnitPath(
        path = scene.shapes.thisNode,
        center = me,
        size = scene.centerNode.node.toPx(),
        color = scene.colors.thisContainer,
        rotation = scene.spinDegrees(),
    )
}

/** The link to the peer [index]: solid and busy while the devices have a session. */
private fun DrawScope.drawMeshLink(
    scene: MeshScene,
    me: Offset,
    peer: Offset,
    index: Int,
) {
    val look = scene.looks[index]
    val dx = peer.x - me.x
    val dy = peer.y - me.y
    val distance = hypot(dx, dy).coerceAtLeast(1f)
    val direction = Offset(dx / distance, dy / distance)
    val link = LinkGeometry(
        start = me + direction * (scene.centerNode.node.toPx() * MESH_EDGE),
        end = peer - direction * (scene.peerNode.node.toPx() * MESH_EDGE),
    )
    drawLink(
        link = link,
        path = scene.shapes.linkPath,
        color = look.link,
        strokeWidth = 2.dp.toPx(),
        solid = if (look.live) 1f else 0f,
        dash = 5.dp.toPx(),
        dashPhase = 0f,
    )
    if (look.live && scene.clock.enabled) {
        // The sync goes both ways.
        drawLinkDots(
            link = link,
            progress = (scene.clock.loop.value + index * DOT_SPREAD) % 1f,
            count = 1,
            radius = 3.5f.dp.toPx(),
            color = look.link,
            alpha = 1f,
            reverse = index % 2 == 1,
        )
    }
}

private const val MESH_LOOP_MILLIS = 2600

private const val MESH_DRIFT_MILLIS = 14000

private const val MESH_SPIN_MILLIS = 36000

private const val DOT_SPREAD = 0.37f
