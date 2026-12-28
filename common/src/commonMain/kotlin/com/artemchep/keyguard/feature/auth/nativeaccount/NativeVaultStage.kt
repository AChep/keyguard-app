@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberLoop
import com.artemchep.keyguard.feature.auth.keyguard.pairing.rememberMotionEnabled
import com.artemchep.keyguard.feature.auth.keyguard.pairing.toUnitPath
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

private val StageHeight = 184.dp

private val DeviceSize = 64.dp

private val DeviceIconSize = 29.dp

private val PersonSize = 50.dp

private val PersonIconSize = 24.dp

private val YouSize = 80.dp

private val YouIconSize = 38.dp

private val CountTextSize = 12.dp

private const val BEAT_MILLIS = 2400

private const val SPIN_MILLIS = 28000

/** When the links start to grow as the stage opens. */
private const val LINKS_OPENING_MILLIS = 180

private const val ONLINE_STIFFNESS = 220f

private const val RELAY_DAMPING = 0.7f

private const val RELAY_STIFFNESS = 260f

private const val COUNT_DAMPING = 0.6f

private const val COUNT_STIFFNESS = 500f

private const val NANOS_PER_SECOND = 1_000_000_000f

/** The most a frame moves the changes on, in seconds: they wait while the app does not draw. */
private const val MAX_FRAME_SECONDS = 0.05f

/**
 * How a new vault syncs. A private vault is a loop of the person's devices. In a shared one the
 * person is in the middle, and each of the others gets the collections they can open, the circles
 * or the diamonds.
 *
 * Without [relayStorage] changes go directly, and wait while one of the two is offline. With it they
 * come online one at a time, and leave the changes at the relay for the others.
 *
 * It is decoration, and has no semantics: the screen says the same in words.
 */
@Composable
internal fun NativeVaultStage(
    type: NativeAccountToken.Type,
    relayStorage: Boolean,
    modifier: Modifier = Modifier,
) {
    val shared = type == NativeAccountToken.Type.Shareable
    val plan = if (shared) NativeVaultPlan.Shared else NativeVaultPlan.Private
    val motionEnabled = rememberMotionEnabled()
    val traffic = remember(plan) { NativeVaultTraffic(plan) }
    LaunchedEffect(traffic, relayStorage, motionEnabled) {
        traffic.run(relayStorage, motionEnabled)
    }
    val shapes = remember { NativeVaultShapes() }
    val nodes = if (shared) nativeVaultPeople(shapes) else nativeVaultDevices(shapes)
    val scene = NativeVaultScene(
        shared = shared,
        plan = plan,
        traffic = traffic,
        nodes = nodes,
        motion = rememberNativeVaultMotion(traffic, nodes, relayStorage, motionEnabled),
        colors = rememberNativeVaultColors(),
        shapes = shapes,
        relayIcon = rememberVectorPainter(Icons.Outlined.Dns),
        text = rememberTextMeasurer(),
        countStyle = MaterialTheme.typography.labelMedium.copy(
            // It has to fit the circle, whatever the font scale is.
            fontSize = with(LocalDensity.current) { CountTextSize.toSp() },
            lineHeight = TextUnit.Unspecified,
        ),
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(StageHeight)
            // Its frames redraw only the stage, not the form under it.
            .graphicsLayer(),
    ) {
        drawNativeVault(scene)
    }
}

/** Moves the changes on with every frame, or shows the still picture while nothing may move. */
private suspend fun NativeVaultTraffic.run(
    relayStorage: Boolean,
    motionEnabled: Boolean,
) {
    val motion = currentCoroutineContext()[MotionDurationScale]
    if (!motionEnabled || motion?.scaleFactor == 0f) {
        settle(relayStorage)
        return
    }
    restart(relayStorage)
    var last = withInfiniteAnimationFrameNanos { it }
    while (true) {
        withInfiniteAnimationFrameNanos { now ->
            val scale = motion?.scaleFactor ?: 1f
            val seconds = (now - last) / NANOS_PER_SECOND
            last = now
            if (scale > 0f) advance((seconds / scale).coerceIn(0f, MAX_FRAME_SECONDS))
        }
    }
}

/** A device or a person, as the stage draws them. */
internal class NativeVaultNode(
    val icon: Painter,
    val outline: Path,
    val container: Color,
    val content: Color,
    val size: Dp,
    val iconSize: Dp,
    /** When it comes in as the stage opens. */
    val openingMillis: Int,
    /** What a person may do with the collections they have. */
    val role: Painter? = null,
)

@Composable
private fun nativeVaultDevices(shapes: NativeVaultShapes): List<NativeVaultNode> {
    val scheme = MaterialTheme.colorScheme

    @Composable
    fun device(
        platform: String,
        openingMillis: Int,
    ) = NativeVaultNode(
        icon = rememberVectorPainter(keyguardPlatformIcon(platform)),
        outline = shapes.node,
        container = scheme.primaryContainer,
        content = scheme.onPrimaryContainer,
        size = DeviceSize,
        iconSize = DeviceIconSize,
        openingMillis = openingMillis,
    )
    return listOf(
        device("android", openingMillis = 0),
        device("macos", openingMillis = 480),
        device("windows", openingMillis = 560),
    )
}

@Composable
private fun nativeVaultPeople(shapes: NativeVaultShapes): List<NativeVaultNode> {
    val scheme = MaterialTheme.colorScheme

    @Composable
    fun person(
        role: ImageVector,
        container: Color,
        content: Color,
        openingMillis: Int,
    ) = NativeVaultNode(
        icon = rememberVectorPainter(Icons.Outlined.Person),
        outline = shapes.node,
        container = container,
        content = content,
        size = PersonSize,
        iconSize = PersonIconSize,
        openingMillis = openingMillis,
        role = rememberVectorPainter(role),
    )
    return listOf(
        NativeVaultNode(
            icon = rememberVectorPainter(Icons.Outlined.Person),
            outline = shapes.you,
            container = scheme.primaryContainer,
            content = scheme.onPrimaryContainer,
            size = YouSize,
            iconSize = YouIconSize,
            openingMillis = 0,
        ),
        person(Icons.Filled.Edit, scheme.secondaryContainer, scheme.onSecondaryContainer, openingMillis = 340),
        person(Icons.Filled.Visibility, scheme.tertiaryContainer, scheme.onTertiaryContainer, openingMillis = 440),
        person(Icons.Filled.Visibility, scheme.tertiaryContainer, scheme.onTertiaryContainer, openingMillis = 540),
    )
}

/** The colors of the stage, from the theme. */
internal class NativeVaultColors(
    val surface: Color,
    val link: Color,
    val idle: Color,
    val first: Color,
    val second: Color,
    val count: Color,
    val onCount: Color,
    val relay: Color,
    val onRelay: Color,
)

@Composable
private fun rememberNativeVaultColors(): NativeVaultColors {
    val scheme = MaterialTheme.colorScheme
    val surface = LocalSurfaceColor.current
    return remember(scheme, surface) {
        NativeVaultColors(
            surface = surface,
            link = scheme.primary,
            idle = scheme.outline,
            first = scheme.primary,
            second = scheme.tertiary,
            count = scheme.tertiary,
            onCount = scheme.onTertiary,
            relay = scheme.tertiaryContainer,
            onRelay = scheme.onTertiaryContainer,
        )
    }
}

/** The unit outlines the stage draws with. */
internal class NativeVaultShapes {
    val you = MaterialShapes.Cookie9Sided.toUnitPath()
    val node = MaterialShapes.Cookie7Sided.toUnitPath()
    val diamond = MaterialShapes.Diamond.toUnitPath()
    val link = Path()
}

/** How far each part of the stage is, from 0 to 1, and its clocks. */
internal class NativeVaultMotion(
    val opening: NativeVaultOpening,
    val online: List<State<Float>>,
    val relay: State<Float>,
    val count: State<Float>,
    val beat: State<Float>,
    val spin: State<Float>,
)

/** The nodes come in one after another, and the links grow from the first of them to the others. */
internal class NativeVaultOpening(
    private val delays: List<Int>,
    motionEnabled: Boolean,
) {
    private val initial = if (motionEnabled) 0f else 1f

    val nodes = delays.map { Animatable(initial) }

    val links = Animatable(initial)

    suspend fun play() = coroutineScope {
        launch { links.open(LINKS_OPENING_MILLIS, spring(stiffness = LINKS_STIFFNESS)) }
        nodes.zip(delays) { node, millis ->
            launch { node.open(millis, spring(NODE_DAMPING, NODE_STIFFNESS)) }
        }
    }

    private suspend fun Animatable<Float, AnimationVector1D>.open(
        delayMillis: Int,
        spec: AnimationSpec<Float>,
    ) {
        // It waits by the clock of the frames, as the animations do.
        animateTo(value, snap(delayMillis))
        animateTo(1f, spec)
    }

    private companion object {
        const val LINKS_STIFFNESS = 120f

        const val NODE_DAMPING = 0.6f

        const val NODE_STIFFNESS = 240f
    }
}

@Composable
private fun rememberNativeVaultMotion(
    traffic: NativeVaultTraffic,
    nodes: List<NativeVaultNode>,
    relayStorage: Boolean,
    motionEnabled: Boolean,
): NativeVaultMotion {
    val opening = remember(traffic) { NativeVaultOpening(nodes.map { it.openingMillis }, motionEnabled) }
    LaunchedEffect(opening) {
        opening.play()
    }

    @Composable
    fun animate(
        on: Boolean,
        spec: AnimationSpec<Float>,
    ) = animateFloatAsState(
        targetValue = if (on) 1f else 0f,
        animationSpec = if (motionEnabled) spec else snap(),
        label = "native_vault_stage",
    )

    return NativeVaultMotion(
        opening = opening,
        online = nodes.indices.map { member ->
            animate(member in traffic.online, spring(stiffness = ONLINE_STIFFNESS))
        },
        relay = animate(relayStorage, spring(RELAY_DAMPING, RELAY_STIFFNESS)),
        count = animate(traffic.waiting > 0, spring(COUNT_DAMPING, COUNT_STIFFNESS)),
        beat = rememberLoop(BEAT_MILLIS, motionEnabled),
        spin = rememberLoop(SPIN_MILLIS, motionEnabled),
    )
}

/** Everything the stage draws with. Its values are read in the draw phase only. */
internal class NativeVaultScene(
    val shared: Boolean,
    val plan: NativeVaultPlan,
    val traffic: NativeVaultTraffic,
    val nodes: List<NativeVaultNode>,
    val motion: NativeVaultMotion,
    val colors: NativeVaultColors,
    val shapes: NativeVaultShapes,
    val relayIcon: Painter,
    val text: TextMeasurer,
    val countStyle: TextStyle,
)

@Preview
@Composable
private fun NativeVaultStagePreview() {
    WizardPreview {
        Column {
            NativeAccountToken.Type.entries.forEach { type ->
                NativeVaultStage(type, relayStorage = false)
                NativeVaultStage(type, relayStorage = true)
            }
        }
    }
}
