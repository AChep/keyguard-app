package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawIcon
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawUnitPath
import com.artemchep.keyguard.feature.auth.keyguard.pairing.smoothStep
import kotlin.math.min
import kotlin.math.sin

private val RoleSize = 20.dp

private val RoleIconSize = 12.dp

private val RoleOffset = 17.dp

/** The gap in the links around who is online, and around the relay. */
private val HaloWidth = 4.dp

private val RoleHaloWidth = 2.dp

private val FirstChangeSize = 11.dp

private val SecondChangeSize = 13.dp

private val CountSize = 20.dp

private val RelayWidth = 92.dp

private val RelayHeight = 34.dp

private val RelayIconSize = 18.dp

private val RelayIconX = (-26).dp

private val RelaySlotX = (-2).dp

private val RelaySlotStep = 17.dp

private val RelaySlotDotSize = 4.dp

private const val LINK_STEPS = 40

private const val LINK_SOLID_ALPHA = 0.55f

private const val LINK_DASHED_ALPHA = 0.8f

/** How much of the direct links stays while the relay is there. */
private const val LINK_BESIDE_RELAY_ALPHA = 0.45f

private const val OFFLINE_ICON_ALPHA = 0.45f

private const val OFFLINE_ROLE_ALPHA = 0.5f

private const val OFFLINE_SCALE = 0.92f

private const val RELAY_SLOT_DOT_ALPHA = 0.35f

private const val BREATHE_SCALE = 0.03f

private const val BREATHE_PHASE_STEP = 0.37f

private const val FULL_TURN = 360f

/** Draws one frame of the [NativeVaultStage]. */
internal fun DrawScope.drawNativeVault(scene: NativeVaultScene) {
    val map = nativeVaultMap(scene)
    drawLinks(scene, map)
    drawTravellingChanges(scene, map)
    drawRelay(scene, map)
    // The first member is on top: the person in the middle covers the ends of the links.
    scene.nodes.indices.reversed().forEach { member ->
        drawNode(scene, map, member)
    }
    drawCount(scene, map)
}

private fun DrawScope.drawLinks(
    scene: NativeVaultScene,
    map: NativeVaultMap,
) {
    val motion = scene.motion
    val relay = motion.relay.value.coerceIn(0f, 1f)
    val grown = motion.opening.links.value.coerceIn(0f, 1f)
    map.stretches(grown).forEach { stretch ->
        drawStretch(
            scene = scene,
            point = stretch.point,
            from = stretch.from,
            to = stretch.to,
            // Solid while both are online.
            solid = min(motion.online[stretch.first].value, motion.online[stretch.second].value),
            alpha = lerp(1f, LINK_BESIDE_RELAY_ALPHA, relay),
        )
    }
    // Whoever is online has a link to the relay.
    scene.nodes.indices.forEach { member ->
        val online = motion.online[member].value
        drawStretch(
            scene = scene,
            point = map.relayLink(member)::point,
            to = online,
            alpha = relay * online * grown,
        )
    }
}

/** Draws a link from [from] to [to] in 0..1 of what [point] goes along: solid at [solid] 1, dashed at 0. */
private fun DrawScope.drawStretch(
    scene: NativeVaultScene,
    point: (Float) -> Offset,
    to: Float,
    alpha: Float,
    from: Float = 0f,
    solid: Float = 1f,
) {
    if (to <= from || alpha <= 0f) return
    val path = scene.shapes.link
    path.rewind()
    for (step in 0..LINK_STEPS) {
        val (x, y) = point(lerp(from, to, step.toFloat() / LINK_STEPS))
        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    if (solid > 0f) {
        drawPath(
            path = path,
            color = scene.colors.link,
            alpha = (solid * alpha * LINK_SOLID_ALPHA).coerceIn(0f, 1f),
            style = Stroke(width = 2.5.dp.toPx()),
        )
    }
    if (solid < 1f) {
        val dash = 4.dp.toPx()
        val gap = 7.dp.toPx()
        drawPath(
            path = path,
            color = scene.colors.idle,
            alpha = ((1f - solid) * alpha * LINK_DASHED_ALPHA).coerceIn(0f, 1f),
            style = Stroke(
                width = 2.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(
                    intervals = floatArrayOf(dash, gap),
                    // Whole dashes in a beat, so that they do not jump as it starts over.
                    phase = -scene.motion.beat.value * (dash + gap) * 2f,
                ),
            ),
        )
    }
}

/** The changes on the direct links, and those on their way to the relay and from it. */
private fun DrawScope.drawTravellingChanges(
    scene: NativeVaultScene,
    map: NativeVaultMap,
) {
    val relay = scene.motion.relay.value
    val direct = smoothStep(from = 0.92f, to = 1f, value = scene.motion.opening.links.value) *
        (1f - smoothStep(from = 0f, to = 0.4f, value = relay))
    if (direct > 0f) {
        scene.traffic.direct.forEach { change ->
            if (change.moving) {
                drawChange(scene, change.collection, map.direct(change.link, change.progress), alpha = direct)
            }
        }
    }
    scene.traffic.flights.forEach { flight ->
        if (flight.progress > 0f) {
            val progress = smoothStep(from = 0f, to = 1f, value = flight.progress)
            val point = map.relayLink(flight.member).point(if (flight.toRelay) 1f - progress else progress)
            drawChange(scene, flight.change.collection, point, alpha = relay)
        }
    }
}

private fun DrawScope.drawChange(
    scene: NativeVaultScene,
    collection: NativeVaultCollection,
    center: Offset,
    alpha: Float = 1f,
    scale: Float = 1f,
) = when (collection) {
    NativeVaultCollection.FIRST -> drawCircle(
        color = scene.colors.first,
        radius = FirstChangeSize.toPx() / 2f * scale,
        center = center,
        alpha = alpha.coerceIn(0f, 1f),
    )

    NativeVaultCollection.SECOND -> drawUnitPath(
        path = scene.shapes.diamond,
        center = center,
        size = SecondChangeSize.toPx() * scale,
        color = scene.colors.second,
        alpha = alpha,
    )
}

/** The relay, with a slot for each change it holds. */
private fun DrawScope.drawRelay(
    scene: NativeVaultScene,
    map: NativeVaultMap,
) {
    val shown = scene.motion.relay.value
    if (shown <= 0f) return
    withTransform({ scale(shown, shown, pivot = map.relay) }) {
        drawPill(map.relay, padding = HaloWidth, color = scene.colors.surface)
        drawPill(map.relay, padding = 0.dp, color = scene.colors.relay)
        drawIcon(
            painter = scene.relayIcon,
            center = map.relay + Offset(RelayIconX.toPx(), 0f),
            size = RelayIconSize.toPx(),
            tint = scene.colors.onRelay,
        )

        fun slot(index: Int) = map.relay + Offset((RelaySlotX + RelaySlotStep * index).toPx(), 0f)
        repeat(NativeVaultTraffic.RELAY_SLOTS) { index ->
            drawCircle(
                color = scene.colors.onRelay,
                radius = RelaySlotDotSize.toPx() / 2f,
                center = slot(index),
                alpha = RELAY_SLOT_DOT_ALPHA,
            )
        }
        scene.traffic.held.forEach { change ->
            val scale = smoothStep(from = 0f, to = 1f, value = change.shown)
            drawChange(scene, change.collection, slot(change.slot), scale = scale)
        }
    }
}

private fun DrawScope.drawPill(
    center: Offset,
    padding: Dp,
    color: Color,
) {
    val size = Size((RelayWidth + padding * 2).toPx(), (RelayHeight + padding * 2).toPx())
    drawRoundRect(
        color = color,
        topLeft = center - Offset(size.width / 2f, size.height / 2f),
        size = size,
        cornerRadius = CornerRadius(size.height / 2f),
    )
}

/** A device or a person: filled while they are online, and a dashed outline while they are not. */
private fun DrawScope.drawNode(
    scene: NativeVaultScene,
    map: NativeVaultMap,
    member: Int,
) {
    val node = scene.nodes[member]
    val motion = scene.motion
    val beat = motion.beat.value
    val grown = motion.opening.nodes[member].value
    val online = motion.online[member].value.coerceIn(0f, 1f)
    val center = map.members[member]
    val rotation = motion.spin.value * if (member % 2 == 0) FULL_TURN else -FULL_TURN
    val breathe = 1f + BREATHE_SCALE * sin(TAU * (beat + member * BREATHE_PHASE_STEP))
    val size = node.size.toPx() * grown * breathe * lerp(OFFLINE_SCALE, 1f, online)

    // The links end before a filled node, and at the outline of an empty one.
    val halo = HaloWidth.toPx() * 2f * grown
    drawUnitPath(node.outline, center, size + halo * online, scene.colors.surface, rotation)
    drawUnitPath(
        path = node.outline,
        center = center,
        size = size,
        color = scene.colors.idle,
        rotation = rotation,
        alpha = 1f - online,
        style = Stroke(width = 2.dp.toPx()),
        dash = 5.dp.toPx(),
        dashPhase = -beat * 10.dp.toPx(),
    )
    drawUnitPath(node.outline, center, size, node.container, rotation, alpha = online)
    drawIcon(
        painter = node.icon,
        center = center,
        size = node.iconSize.toPx(),
        tint = node.content,
        alpha = lerp(OFFLINE_ICON_ALPHA, 1f, online),
        scale = grown,
    )
    if (node.role != null) {
        val corner = center + Offset(RoleOffset.toPx(), RoleOffset.toPx()) * grown
        drawBadge(scene, corner, RoleSize * grown, node.content, alpha = lerp(OFFLINE_ROLE_ALPHA, 1f, online))
        drawIcon(node.role, corner, RoleIconSize.toPx(), scene.colors.surface, scale = grown)
    }
}

/** How many changes wait for the one who is offline. */
private fun DrawScope.drawCount(
    scene: NativeVaultScene,
    map: NativeVaultMap,
) {
    val shown = scene.motion.count.value
    if (shown <= 0f) return
    drawBadge(scene, map.count, CountSize * shown, scene.colors.count)
    val text = scene.text.measure(scene.traffic.lastWaiting.toString(), scene.countStyle)
    withTransform({ scale(shown, shown, pivot = map.count) }) {
        drawText(
            textLayoutResult = text,
            color = scene.colors.onCount,
            topLeft = map.count - Offset(text.size.width / 2f, text.size.height / 2f),
        )
    }
}

/** A circle that is cut out of what is under it. */
private fun DrawScope.drawBadge(
    scene: NativeVaultScene,
    center: Offset,
    size: Dp,
    color: Color,
    alpha: Float = 1f,
) {
    if (size <= 0.dp) return
    drawCircle(scene.colors.surface, radius = (size / 2 + RoleHaloWidth).toPx(), center = center)
    drawCircle(color, radius = size.toPx() / 2f, center = center, alpha = alpha)
}
