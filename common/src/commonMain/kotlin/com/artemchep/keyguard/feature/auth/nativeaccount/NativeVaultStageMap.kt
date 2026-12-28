package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.LinkGeometry
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// Where the middle of the scene is, from the middle of the stage: it makes room for the relay.

private val DevicesY = (-11).dp

private val DevicesBelowRelayY = 7.dp

private val PeopleY = (-2).dp

private val PeopleBelowRelayY = 11.dp

/** Where the relay is, from the middle of the scene. */
private val RelayY = (-78).dp

private val LoopRadiusX = 140.dp

private val LoopRadiusY = 47.dp

private val PeopleDistance = 126.dp

private const val LOOP_RADIUS_X_RATIO = 0.4f

private const val PEOPLE_DISTANCE_RATIO = 0.36f

/** Where on the loop the first device is, as a part of the turn. The others follow it clockwise. */
private const val LOOP_START = 150f / 360f

private const val LOOP_WAVE = 0.03f

private const val LOOP_WAVES = 5f

private val DirectLinkAmplitude = 6.dp

private val RelayLinkAmplitude = 3.dp

private const val LINK_WAVES = 1.5f

private const val LINK_PHASE_STEP = 0.3f

internal const val TAU = 2f * PI.toFloat()

/** A part of the link between two members, from [from] to [to] in 0..1 of what [point] goes along. */
internal class NativeVaultStretch(
    val first: Int,
    val second: Int,
    val from: Float,
    val to: Float,
    val point: (Float) -> Offset,
)

/** Returns where everything in the [scene] is now. */
internal fun DrawScope.nativeVaultMap(scene: NativeVaultScene): NativeVaultMap {
    val beat = scene.motion.beat.value
    val relay = scene.motion.relay.value
    return if (scene.shared) {
        NativeVaultPeopleMap(this, beat, relay, scene.plan)
    } else {
        NativeVaultDevicesMap(this, beat, relay, devices = scene.nodes.size)
    }
}

/** Where everything is in one frame, in pixels. The scene is [shift] below the middle of the stage. */
internal sealed class NativeVaultMap(
    stage: DrawScope,
    shift: Dp,
    protected val beat: Float,
) : Density by stage {
    protected val center = stage.center + Offset(0f, shift.toPx())

    abstract val members: List<Offset>

    /** Where the count of the waiting changes is: beside the first member. */
    abstract val count: Offset

    val relay = center + Offset(0f, RelayY.toPx())

    /** The direct links while they are [grown] so far, from 0 to 1. */
    abstract fun stretches(grown: Float): List<NativeVaultStretch>

    /** Returns the point at [t] in 0..1 of a direct link of the plan. */
    abstract fun direct(
        link: Int,
        t: Float,
    ): Offset

    /** The link from the relay to the [member]. */
    fun relayLink(member: Int) = link(relay, member, RelayLinkAmplitude)

    protected fun link(
        start: Offset,
        member: Int,
        amplitude: Dp,
    ) = LinkGeometry(
        start = start,
        end = members[member],
        amplitude = amplitude.toPx(),
        phase = beat - member * LINK_PHASE_STEP,
        waves = LINK_WAVES,
    )
}

/** The devices of a private vault, evenly on a loop. */
private class NativeVaultDevicesMap(
    stage: DrawScope,
    beat: Float,
    relay: Float,
    private val devices: Int,
) : NativeVaultMap(stage, shift = lerp(DevicesY, DevicesBelowRelayY, relay), beat) {
    private val radius = Offset(min(stage.size.width * LOOP_RADIUS_X_RATIO, LoopRadiusX.toPx()), LoopRadiusY.toPx())

    override val members = List(devices) { loop(it.toFloat() / devices) }

    override val count = members.first() + Offset(22.dp.toPx(), (-24).dp.toPx())

    /** Returns the point at [t] in 0..1 of the loop. Its wave is still at the devices. */
    private fun loop(t: Float): Offset {
        val envelope = sin(PI.toFloat() * devices * t)
        val wave = 1f + LOOP_WAVE * envelope * sin(TAU * (LOOP_WAVES * t - beat))
        val angle = TAU * (LOOP_START - t)
        return center + Offset(radius.x * cos(angle), -radius.y * sin(angle)) * wave
    }

    /** They grow from the first device both ways round, until the loop closes. */
    override fun stretches(grown: Float) = buildList {
        repeat(devices) { link ->
            val next = (link + 1) % devices
            val from = link.toFloat() / devices
            val to = (link + 1f) / devices
            if (grown >= 1f) {
                add(NativeVaultStretch(link, next, from, to, ::loop))
            } else {
                add(NativeVaultStretch(link, next, from, min(to, grown / 2f), ::loop))
                add(NativeVaultStretch(link, next, max(from, 1f - grown / 2f), to, ::loop))
            }
        }
    }

    override fun direct(
        link: Int,
        t: Float,
    ) = loop((link + t) / devices)
}

/** The people of a shared vault: you in the middle, the others at the sides. */
private class NativeVaultPeopleMap(
    stage: DrawScope,
    beat: Float,
    relay: Float,
    private val plan: NativeVaultPlan,
) : NativeVaultMap(stage, shift = lerp(PeopleY, PeopleBelowRelayY, relay), beat) {
    private val distance = min(stage.size.width * PEOPLE_DISTANCE_RATIO, PeopleDistance.toPx())

    /** You make room for the relay. */
    private val you = center + Offset(0f, 24.dp.toPx() * relay)

    override val members = listOf(
        you,
        center + Offset(-distance, 4.dp.toPx()),
        center + Offset(distance, (-42).dp.toPx()),
        center + Offset(distance * 0.96f, 46.dp.toPx()),
    )

    override val count = you + Offset(30.dp.toPx(), (-30).dp.toPx())

    override fun stretches(grown: Float) = members.indices.drop(1).map { person ->
        NativeVaultStretch(0, person, 0f, grown, line(person)::point)
    }

    private fun line(person: Int) = link(you, person, DirectLinkAmplitude)

    override fun direct(
        link: Int,
        t: Float,
    ): Offset {
        val ends = plan.links[link]
        return if (ends.from == 0) line(ends.to).point(t) else line(ends.from).point(1f - t)
    }
}
