@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)
@file:Suppress("TooManyFunctions") // The route as a line and as a triangle, and their parts.

package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.artemchep.keyguard.feature.auth.keyguard.pairing.LinkGeometry
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawEchoes
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawLink
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawLinkDots
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawUnitPath
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberLoop
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberTurn
import com.artemchep.keyguard.feature.auth.keyguard.pairing.toUnitPath
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The middle of the nodes, from the top. */
private val RouteNodeY = 56.dp

private val RouteThisNode = 64.dp

private val RouteThisIcon = 28.dp

private val RouteRelayNode = 56.dp

private val RouteRelayIcon = 24.dp

/** The placeholder for an account with no other device. */
private val RouteEmptyNode = 52.dp

private val RouteEmptyIcon = 22.dp

/** The pill of the other devices around their stack: its height, and its room on each side. */
private val RoutePeersHeight = 44.dp

private val RoutePeersPadding = 8.dp

/** The most the outer nodes sit from the middle one. */
private val RouteMaxSide = 152.dp

/** How far the labels sit under the middle of the nodes. */
private val RouteLabelTop = 38.dp

private val RouteLabelMinWidth = 72.dp

private const val ROUTE_LABEL_LINES = 2

/** The height of the route as a triangle, see [KeyguardSyncRouteState.directHealth]. */
private val RouteTriangleHeight = 244.dp

/** The middle of the relay, at the top of the triangle, from the top: its name sits above it. */
private val RouteTriangleRelayY = 76.dp

/** The middle of this device and of the other devices, at the foot of the triangle, from the top. */
private val RouteTriangleFootY = 152.dp

/** The gap between the relay and its name above it. */
private val RouteTriangleLabelGap = 8.dp

/** The room the names keep from the sides of the triangle. */
private val RouteTriangleLabelMargin = 16.dp

private const val ROUTE_SIDE_RATIO = 0.33f

private const val ROUTE_EDGE = 0.46f

private const val ROUTE_ECHO_REACH = 1.7f

private const val FULL_TURN = 360f

/**
 * The route of a sync: this device, [KeyguardSyncRouteState.thisPlatform], on the left; the relay
 * in the middle; the other devices on the right, as a stack, or a node that stands for one to
 * add. The names sit under their nodes. Where the state has a
 * [KeyguardSyncRouteState.directHealth], the route is a triangle instead: the relay at the top,
 * its name above it, and this device and the other devices under it, linked directly. The route
 * is drawn so in either layout direction. Each hop is solid while it is up and dashed while it is
 * down; dots travel the way changes wait to go, on the hops that are up, and both ways, along
 * waving links, while a sync runs. In the triangle only the direct link carries them: the links of
 * the relay stay still, there when needed. While a sync runs the nodes turn, and the relay of the
 * line echoes. Everything moves in the draw phase only; nothing moves, and no clock runs, while
 * there is nothing to show, or the system turns animations off. Screen readers skip it: the
 * sections under it say the same.
 */
@Composable
internal fun KeyguardSyncRoute(
    state: KeyguardSyncRouteState,
    modifier: Modifier = Modifier,
) {
    val direct = state.directHealth != null
    val motion = rememberRouteMotion(state)
    val colors = rememberRouteColors(state)
    val shapes = remember { RouteShapes() }
    val relayIcon = if (state.relayHealth == KeyguardDevicesState.Health.ERROR) {
        Icons.Outlined.CloudOff
    } else {
        Icons.Outlined.Cloud
    }
    val painters = RoutePainters(
        thisIcon = rememberVectorPainter(keyguardPlatformIcon(state.thisPlatform)),
        relayIcon = rememberVectorPainter(relayIcon),
        emptyIcon = rememberVectorPainter(Icons.Outlined.Devices),
    )
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth().clearAndSetSemantics { }) {
        val scene = RouteScene.of(
            density = density,
            width = constraints.maxWidth.toFloat(),
            peers = state.peerPlatforms.size,
            direct = direct,
            motion = motion,
            colors = colors,
            shapes = shapes,
            painters = painters,
        )
        // The relay row below shows the full hostname. Let only that label truncate
        // when the two device labels fit at the current font scale.
        val labelStyle = MaterialTheme.typography.labelMedium
        val measurer = rememberTextMeasurer()
        val labelWidth = with(density) { (scene.side.toDp() - 8.dp).coerceAtLeast(0.dp) }
        val labelWidthPx = with(density) { labelWidth.roundToPx() }
        val showLabels = direct || listOf(state.thisLabel, state.peersLabel).all { label ->
            measurer.measure(label, labelStyle, softWrap = false).size.width <= labelWidthPx
        }
        val height = when {
            direct -> RouteTriangleHeight
            showLabels -> RouteNodeY + RouteLabelTop + with(density) { labelStyle.lineHeight.toDp() } + DeviceStatusGap
            else -> RouteNodeY + RouteThisNode / 2 + DeviceStatusGap
        }
        Canvas(Modifier.fillMaxWidth().height(height)) { drawRoute(scene) }
        KeyguardSyncRouteOverlay(state, scene, labelWidth.takeIf { showLabels })
    }
}

/**
 * What sits on the drawing: the stack of the other devices, and the names of the three. They are
 * placed from the left, as the drawing is, in either layout direction.
 */
@Composable
private fun BoxScope.KeyguardSyncRouteOverlay(
    state: KeyguardSyncRouteState,
    scene: RouteScene,
    labelWidth: Dp?,
) {
    val density = LocalDensity.current
    if (scene.hasPeers) {
        Box(
            modifier = Modifier
                .align(AbsoluteAlignment.TopLeft)
                .absoluteOffset { (scene.peersCenter - Offset(scene.peersWidth, scene.peersHeight) / 2f).round() }
                .size(with(density) { DpSize(scene.peersWidth.toDp(), scene.peersHeight.toDp()) }),
            contentAlignment = Alignment.Center,
        ) {
            KeyguardDevicesStack(
                platforms = state.peerPlatforms,
                connected = state.peersReach == KeyguardDevicesState.Health.OK,
            )
        }
    }
    if (labelWidth == null) return
    if (scene.direct) {
        KeyguardSyncRouteTriangleLabels(
            state = state,
            scene = scene,
        )
        return
    }
    listOf(
        scene.thisCenter to state.thisLabel,
        scene.relayCenter to state.relayLabel,
        scene.peersCenter to state.peersLabel,
    ).forEach { (center, label) ->
        KeyguardSyncRouteLabel(
            x = center.x,
            top = with(density) { center.y + RouteLabelTop.toPx() },
            width = labelWidth,
            text = label,
            maxLines = 1,
        )
    }
}

/**
 * The names of the triangle: the relay's above it, clear of its links, and the others' under their
 * nodes, each no wider than fits between its node and the side, and kept off the side.
 */
@Composable
private fun BoxScope.KeyguardSyncRouteTriangleLabels(
    state: KeyguardSyncRouteState,
    scene: RouteScene,
) = with(LocalDensity.current) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium
    val margin = RouteTriangleLabelMargin.toPx()
    // Nothing else sits at the top: the name of the relay may take most of the width.
    val relayWidth = min(scene.side * 2f, scene.width - margin * 2f)
    val relayBottom = scene.relayCenter.y - scene.relayNode / 2f - RouteTriangleLabelGap.toPx()
    Box(
        modifier = Modifier
            .align(AbsoluteAlignment.TopLeft)
            .absoluteOffset { IntOffset((scene.relayCenter.x - relayWidth / 2f).roundToInt(), 0) }
            .size(width = relayWidth.toDp(), height = relayBottom.toDp()),
        contentAlignment = Alignment.BottomCenter,
    ) {
        KeyguardSyncRouteText(
            text = state.relayLabel,
        )
    }
    // As wide as a name of the line, and at most half the route: the other name sits beside it.
    val preferred = max(scene.side - 8.dp.toPx(), RouteLabelMinWidth.toPx())
    val widest = max(preferred, (scene.width - margin * 2f - 8.dp.toPx()) / 2f)
    listOf(
        scene.thisCenter to state.thisLabel,
        scene.peersCenter to state.peersLabel,
    ).forEach { (center, label) ->
        // Centered under the node, as wide as the room to the side allows. A name that needs more
        // lines there, as in a large font, takes more room, and moves in from the side.
        val room = (min(center.x, scene.width - center.x) - margin) * 2f
        val narrow = max(min(preferred, room), RouteLabelMinWidth.toPx())
        val fit = listOf(narrow, preferred, widest)
            .asSequence()
            .map { width ->
                width to measurer.measure(
                    text = label,
                    style = style,
                    maxLines = ROUTE_LABEL_LINES,
                    constraints = Constraints(maxWidth = width.roundToInt()),
                )
            }
            .firstOrNull { (_, layout) -> !layout.hasVisualOverflow }
        val width = fit?.first ?: widest
        // What the name takes of it, its longest line, is kept off the side.
        val used = fit?.second
            ?.let { layout -> (0 until layout.lineCount).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) } }
            ?: width
        val x = center.x
            .coerceAtLeast(margin + used / 2f)
            .coerceAtMost(scene.width - margin - used / 2f)
        KeyguardSyncRouteLabel(
            x = x,
            top = center.y + RouteLabelTop.toPx(),
            width = width.toDp(),
            text = label,
        )
    }
}

/** A name of the route, [width] wide: its middle at [x], and its top at [top], in pixels. */
@Composable
private fun BoxScope.KeyguardSyncRouteLabel(
    x: Float,
    top: Float,
    width: Dp,
    text: String,
    maxLines: Int = ROUTE_LABEL_LINES,
) {
    KeyguardSyncRouteText(
        maxLines = maxLines,
        modifier = Modifier
            .align(AbsoluteAlignment.TopLeft)
            .absoluteOffset {
                val left = x - width.toPx() / 2f
                IntOffset(left.roundToInt(), top.roundToInt())
            }
            .width(width),
        text = text,
    )
}

/** A name of the route: centered, in up to [ROUTE_LABEL_LINES] lines. */
@Composable
private fun KeyguardSyncRouteText(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = ROUTE_LABEL_LINES,
) {
    Text(
        modifier = modifier,
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * What of the route moves: its clocks, and how far each hop and each way is on, in 0..1. A clock
 * runs only while what it moves shows, and stands at 0 otherwise; the [spin] stops where it is.
 */
private class RouteMotion(
    val enabled: Boolean,
    val loop: State<Float>,
    val busyLoop: State<Float>,
    val echo: State<Float>,
    val spin: State<Float>,
    val relaySolid: State<Float>,
    val peersSolid: State<Float>,
    val directSolid: State<Float>,
    val sending: State<Float>,
    val sendingToPeers: State<Float>,
    val receiving: State<Float>,
    val busy: State<Float>,
)

@Composable
private fun animateRouteActivity(
    active: Boolean,
    spec: AnimationSpec<Float>,
) = animateFloatAsState(if (active) 1f else 0f, spec)

@Composable
private fun rememberRouteMotion(state: KeyguardSyncRouteState): RouteMotion {
    val enabled = rememberMotionEnabled()
    val direct = state.directHealth != null
    val spec: AnimationSpec<Float> = if (enabled) MaterialTheme.motionScheme.slowEffectsSpec() else snap()
    val relaySolid = animateFloatAsState(state.relayHealth.solid, spec)
    val peersSolid = animateFloatAsState(state.peersHealth.solid, spec)
    val directSolid = animateFloatAsState(state.directHealth.solid, spec)
    val sending = animateRouteActivity(state.sending || state.busy, spec)
    val sendingToPeers = animateRouteActivity(state.sendingToPeers || state.busy, spec)
    val receiving = animateRouteActivity(state.receiving || state.busy, spec)
    val busy = animateRouteActivity(state.busy, spec)
    // Read as they cross 0 only: a frame of their animations does not compose again.
    val busyShows by remember(busy) { derivedStateOf { busy.value > 0f } }
    val dotsShow by remember(direct, relaySolid, peersSolid, directSolid, sending, receiving, busy) {
        derivedStateOf {
            routeDotsShow(
                // In the triangle, the dots travel the direct link only.
                solid = if (direct) directSolid.value else maxOf(relaySolid.value, peersSolid.value),
                waits = maxOf(sending.value, receiving.value),
                busy = busy.value,
            )
        }
    }
    return RouteMotion(
        enabled = enabled,
        loop = rememberLoop(ROUTE_LOOP_MILLIS, enabled && dotsShow),
        busyLoop = rememberLoop(ROUTE_BUSY_LOOP_MILLIS, enabled && busyShows),
        // The relay of the triangle does not echo: it is there when needed.
        echo = rememberLoop(ROUTE_ECHO_MILLIS, enabled && busyShows && !direct),
        spin = rememberTurn(ROUTE_SPIN_MILLIS, enabled && state.busy),
        relaySolid = relaySolid,
        peersSolid = peersSolid,
        directSolid = directSolid,
        sending = sending,
        sendingToPeers = sendingToPeers,
        receiving = receiving,
        busy = busy,
    )
}

/**
 * The dots move by their own clock while a hop is at all [solid] and changes at all [waits]; not
 * while a sync is at all [busy]: its own clock moves them then.
 */
private fun routeDotsShow(
    solid: Float,
    waits: Float,
    busy: Float,
): Boolean = solid > 0f && waits > 0f && busy == 0f

/** A hop is up, and drawn solid, while the devices or the relay at its ends have it; not while it connects. */
private val KeyguardDevicesState.Health.isLive: Boolean
    get() = this == KeyguardDevicesState.Health.OK

/** How solid a hop is drawn: 1 while it is up, 0, dashed, while it is down or not shown. */
private val KeyguardDevicesState.Health?.solid: Float
    get() = if (this?.isLive == true) 1f else 0f

/**
 * How this device reaches the other devices, as their node and its dot show it: directly while the
 * triangle's direct link is up, else as [KeyguardSyncRouteState.peersHealth] says, whatever the
 * relay's hop does.
 */
private val KeyguardSyncRouteState.peersReach: KeyguardDevicesState.Health
    get() = directHealth?.takeIf { it.isLive } ?: peersHealth

/** The colors of the route; those that follow the state change in the draw phase only. */
private class RouteColors(
    val thisContainer: Color,
    val thisContent: Color,
    val relayContainer: State<Color>,
    val relayContent: State<Color>,
    val relayLink: State<Color>,
    val peersContainer: State<Color>,
    val peersLink: State<Color>,
    val directLink: State<Color>,
    val outline: Color,
)

@Composable
private fun rememberRouteColors(state: KeyguardSyncRouteState): RouteColors {
    val spec: AnimationSpec<Color> = if (rememberMotionEnabled()) {
        MaterialTheme.motionScheme.defaultEffectsSpec()
    } else {
        snap()
    }
    val relay = state.relayHealth.meshLook()
    val peers = state.peersHealth.meshLook()
    return RouteColors(
        thisContainer = MaterialTheme.colorScheme.primaryContainer,
        thisContent = MaterialTheme.colorScheme.onPrimaryContainer,
        relayContainer = animateColorAsState(relay.container, spec),
        relayContent = animateColorAsState(relay.content, spec),
        relayLink = animateColorAsState(relay.link, spec),
        peersContainer = animateColorAsState(state.peersReach.meshLook().container, spec),
        peersLink = animateColorAsState(peers.link, spec),
        directLink = animateColorAsState(state.directHealth.meshLook().link, spec),
        outline = MaterialTheme.colorScheme.outline,
    )
}

/** The unit outlines the route draws with: the devices as on the mesh, the relay as a cloud. */
private class RouteShapes {
    val thisNode = MaterialShapes.Cookie9Sided.toUnitPath()
    val relayNode = MaterialShapes.Puffy.toUnitPath()
    val emptyNode = MaterialShapes.Cookie7Sided.toUnitPath()
    val linkPath = Path()
}

private class RoutePainters(
    val thisIcon: Painter,
    val relayIcon: Painter,
    val emptyIcon: Painter,
)

/**
 * Everything one frame of the route needs. Its animated values are read in the draw phase only,
 * so the frames of the animation do not recompose.
 */
private class RouteScene(
    val thisCenter: Offset,
    val relayCenter: Offset,
    val peersCenter: Offset,
    val thisNode: Float,
    val relayNode: Float,
    val peersWidth: Float,
    val peersHeight: Float,
    val hasPeers: Boolean,
    /** `true` if the route is a triangle, with the direct link along its foot. */
    val direct: Boolean,
    val width: Float,
    val motion: RouteMotion,
    val colors: RouteColors,
    val shapes: RouteShapes,
    val painters: RoutePainters,
) {
    /** How far the outer nodes sit from the middle one. */
    val side: Float get() = relayCenter.x - thisCenter.x

    fun spinDegrees() = motion.spin.value * FULL_TURN

    /**
     * Returns how far the edge of the other devices' node is from its middle toward the [target]:
     * the edge of their pill, or, for the node that adds one, of a circle.
     */
    fun peersEdge(target: Offset): Float {
        val delta = target - peersCenter
        val length = delta.getDistance()
        if (length <= 0f) return 0f
        val ux = abs(delta.x) / length
        val uy = abs(delta.y) / length
        val radius = peersHeight / 2f
        // Half the straight part of the pill.
        val straight = (peersWidth / 2f - radius).coerceAtLeast(0f)
        return if (uy > 0f && radius / uy * ux <= straight) {
            radius / uy
        } else {
            straight * ux + sqrt(radius * radius - straight * straight * uy * uy)
        }
    }

    companion object {
        /**
         * The route [width] pixels wide, with [peers] other devices, in the [density]: a line, or
         * a triangle if [direct].
         */
        @Suppress("LongParameterList") // A scene, and what it draws with.
        fun of(
            density: Density,
            width: Float,
            peers: Int,
            direct: Boolean,
            motion: RouteMotion,
            colors: RouteColors,
            shapes: RouteShapes,
            painters: RoutePainters,
        ): RouteScene = with(density) {
            val middle = width / 2f
            val side = min(width * ROUTE_SIDE_RATIO, RouteMaxSide.toPx())
            val relayY = if (direct) RouteTriangleRelayY.toPx() else RouteNodeY.toPx()
            val y = if (direct) RouteTriangleFootY.toPx() else RouteNodeY.toPx()
            // The stack of the other devices, see [KeyguardDevicesStack], in its pill.
            val peersWidth = if (peers > 0) {
                keyguardAvatarStackWidth(peers) + RoutePeersPadding * 2
            } else {
                RouteEmptyNode
            }
            RouteScene(
                thisCenter = Offset(middle - side, y),
                relayCenter = Offset(middle, relayY),
                peersCenter = Offset(middle + side, y),
                thisNode = RouteThisNode.toPx(),
                relayNode = RouteRelayNode.toPx(),
                peersWidth = peersWidth.toPx(),
                peersHeight = if (peers > 0) RoutePeersHeight.toPx() else RouteEmptyNode.toPx(),
                hasPeers = peers > 0,
                direct = direct,
                width = width,
                motion = motion,
                colors = colors,
                shapes = shapes,
                painters = painters,
            )
        }
    }
}

private fun DrawScope.drawRoute(scene: RouteScene) {
    if (scene.direct) {
        drawTriangleLinks(scene)
    } else {
        drawLineLinks(scene)
    }
    drawRouteNodes(scene)
}

/** The hops of the line, through the relay; it echoes while a sync runs. */
private fun DrawScope.drawLineLinks(scene: RouteScene) {
    val motion = scene.motion
    val colors = scene.colors
    val busy = motion.busy.value
    // While a sync runs, the links wave, faster dots on them.
    val amplitude = busy * 3.dp.toPx()
    val phase = motion.busyLoop.value
    val toRelay = LinkGeometry(
        start = scene.thisCenter + Offset(scene.thisNode * ROUTE_EDGE, 0f),
        end = scene.relayCenter - Offset(scene.relayNode / 2f + 2.dp.toPx(), 0f),
        amplitude = amplitude,
        phase = phase,
    )
    val toPeers = LinkGeometry(
        start = scene.relayCenter + Offset(scene.relayNode / 2f + 2.dp.toPx(), 0f),
        end = scene.peersCenter - Offset(scene.peersWidth / 2f + 4.dp.toPx(), 0f),
        amplitude = amplitude,
        phase = phase,
    )
    val relaySolid = motion.relaySolid.value
    val peersSolid = motion.peersSolid.value
    drawRouteLink(scene, toRelay, colors.relayLink.value, relaySolid)
    drawRouteLink(scene, toPeers, colors.peersLink.value, peersSolid)
    // Dots only on a hop that is up: what waits for one that is down stays where it is.
    val progress = if (busy > 0f) motion.busyLoop.value else motion.loop.value
    drawRouteDots(toRelay, progress, colors.relayLink.value, relaySolid, motion)
    drawRouteDots(
        toPeers,
        (progress + HOP_OFFSET) % 1f,
        colors.peersLink.value,
        peersSolid,
        motion,
        sending = motion.sendingToPeers.value,
    )
    // The relay echoes while a sync runs.
    if (motion.enabled && busy > 0f) {
        drawEchoes(
            path = scene.shapes.relayNode,
            center = scene.relayCenter,
            from = scene.relayNode,
            to = scene.relayNode * ROUTE_ECHO_REACH,
            progress = motion.echo.value,
            color = colors.relayLink.value,
            alpha = relaySolid * busy,
            strokeWidth = 1.5f.dp.toPx(),
            rotation = -scene.spinDegrees(),
            count = 2,
        )
    }
}

/**
 * The links of the triangle: those of the relay, still, from the top to either side, and the
 * direct one along the foot, that carries the changes as the hops of the line do.
 */
private fun DrawScope.drawTriangleLinks(scene: RouteScene) {
    val motion = scene.motion
    val colors = scene.colors
    val busy = motion.busy.value
    val relayEdge = scene.relayNode / 2f + 2.dp.toPx()
    val toRelay = LinkGeometry(
        start = scene.thisCenter.toward(scene.relayCenter, scene.thisNode * ROUTE_EDGE),
        end = scene.relayCenter.toward(scene.thisCenter, relayEdge),
    )
    val toPeers = LinkGeometry(
        start = scene.relayCenter.toward(scene.peersCenter, relayEdge),
        end = scene.peersCenter.toward(scene.relayCenter, scene.peersEdge(scene.relayCenter) + 4.dp.toPx()),
    )
    // While a sync runs, the direct link waves, faster dots on it.
    val direct = LinkGeometry(
        start = scene.thisCenter + Offset(scene.thisNode * ROUTE_EDGE, 0f),
        end = scene.peersCenter - Offset(scene.peersWidth / 2f + 4.dp.toPx(), 0f),
        amplitude = busy * 3.dp.toPx(),
        phase = motion.busyLoop.value,
    )
    val directSolid = motion.directSolid.value
    drawRouteLink(scene, toRelay, colors.relayLink.value, motion.relaySolid.value)
    drawRouteLink(scene, toPeers, colors.peersLink.value, motion.peersSolid.value)
    drawRouteLink(scene, direct, colors.directLink.value, directSolid)
    val progress = if (busy > 0f) motion.busyLoop.value else motion.loop.value
    drawRouteDots(direct, progress, colors.directLink.value, directSolid, motion)
}

/** Returns the point [distance] pixels from this one toward the [target]. */
private fun Offset.toward(
    target: Offset,
    distance: Float,
): Offset {
    val delta = target - this
    val length = delta.getDistance()
    return if (length > 0f) this + delta * (distance / length) else this
}

private fun DrawScope.drawRouteLink(
    scene: RouteScene,
    link: LinkGeometry,
    color: Color,
    solid: Float,
) {
    drawLink(
        link = link,
        path = scene.shapes.linkPath,
        color = color,
        strokeWidth = 2.dp.toPx(),
        solid = solid,
        dash = 5.dp.toPx(),
        dashPhase = 0f,
    )
}

/** The dots of a hop that is [solid]: toward the other devices while sending, back while receiving. */
private fun DrawScope.drawRouteDots(
    link: LinkGeometry,
    progress: Float,
    color: Color,
    solid: Float,
    motion: RouteMotion,
    sending: Float = motion.sending.value,
) {
    // Still dots say nothing: none while nothing moves.
    if (!motion.enabled) return
    val radius = 3.5f.dp.toPx()
    drawLinkDots(
        link = link,
        progress = progress,
        count = 2,
        radius = radius,
        color = color,
        alpha = sending * solid,
    )
    drawLinkDots(
        link = link,
        progress = (progress + BACK_OFFSET) % 1f,
        count = 2,
        radius = radius,
        color = color,
        alpha = motion.receiving.value * solid,
        reverse = true,
    )
}

private fun DrawScope.drawRouteNodes(scene: RouteScene) {
    val colors = scene.colors
    val spin = scene.spinDegrees()
    drawUnitPath(
        path = scene.shapes.thisNode,
        center = scene.thisCenter,
        size = scene.thisNode,
        color = colors.thisContainer,
        rotation = spin,
    )
    drawRouteIcon(scene.painters.thisIcon, scene.thisCenter, RouteThisIcon.toPx(), colors.thisContent)
    drawUnitPath(
        path = scene.shapes.relayNode,
        center = scene.relayCenter,
        size = scene.relayNode,
        color = colors.relayContainer.value,
        rotation = -spin,
    )
    drawRouteIcon(scene.painters.relayIcon, scene.relayCenter, RouteRelayIcon.toPx(), colors.relayContent.value)
    if (scene.hasPeers) {
        // The stack of the devices sits on it.
        drawRoundRect(
            color = colors.peersContainer.value,
            topLeft = scene.peersCenter - Offset(scene.peersWidth, scene.peersHeight) / 2f,
            size = Size(scene.peersWidth, scene.peersHeight),
            cornerRadius = CornerRadius(scene.peersHeight / 2f),
        )
    } else {
        // A device to add: an outline, dashed.
        drawUnitPath(
            path = scene.shapes.emptyNode,
            center = scene.peersCenter,
            size = scene.peersHeight,
            color = colors.outline,
            rotation = spin,
            style = Stroke(width = 1.5f.dp.toPx()),
            dash = 4.dp.toPx(),
        )
        drawRouteIcon(scene.painters.emptyIcon, scene.peersCenter, RouteEmptyIcon.toPx(), colors.outline)
    }
}

private fun DrawScope.drawRouteIcon(
    painter: Painter,
    center: Offset,
    size: Float,
    tint: Color,
) {
    translate(left = center.x - size / 2f, top = center.y - size / 2f) {
        with(painter) {
            draw(Size(size, size), colorFilter = ColorFilter.tint(tint))
        }
    }
}

private const val ROUTE_LOOP_MILLIS = 2600

private const val ROUTE_BUSY_LOOP_MILLIS = 1300

private const val ROUTE_ECHO_MILLIS = 3200

private const val ROUTE_SPIN_MILLIS = 36000

/** The dots of the second hop trail those of the first. */
private const val HOP_OFFSET = 0.5f

/** The dots that come back sit between those that go. */
private const val BACK_OFFSET = 0.25f
