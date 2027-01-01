@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)

package com.artemchep.keyguard.di

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.use
import com.artemchep.keyguard.common.service.vault.testVaultSession
import com.artemchep.keyguard.feature.home.ResponsiveLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.koin.compose.koinInject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The home screen looks up its dependencies in `ResponsiveLayout`, so while it is measured. */
class VaultSessionLayoutRaceTest {
    @Test
    fun `window resize of an open session looks up again`() = scene { harness ->
        harness.resize()
        harness.frame()
        assertEquals(2, harness.lookups.size)
    }

    @Test
    fun `window resize in the frame after the session closed`() = scene { harness ->
        harness.session.close()
        harness.resize()
        harness.frame()
        assertEquals(1, harness.lookups.size)
        assertFalse(harness.isContainerOpen())
    }

    @Test
    fun `session closes between recomposition and measurement of a resized window`() = scene { harness ->
        harness.beforeMeasure = harness.session::close
        harness.resize()
        harness.frame()
        assertEquals(1, harness.lookups.size)
        assertTrue(harness.isContainerOpen())

        harness.resize()
        harness.frame()
        assertEquals(1, harness.lookups.size)
        assertFalse(harness.isContainerOpen())
    }

    @Test
    fun `pointer input remeasures a resized window after the scope expires before the next frame`() = scene { harness ->
        harness.session.close()
        harness.scheduler.runCurrent()
        assertTrue(harness.disposedWhileScopeOpen)
        harness.scheduler.advanceUntilIdle()
        assertFalse(harness.isContainerOpen())

        // The first measure used to throw from Koin, leaving Compose unable to measure again.
        repeat(2) {
            harness.resize()
            harness.scene.sendPointerEvent(PointerEventType.Move, Offset(10f, 10f))
        }
        harness.frame()
        assertEquals(1, harness.lookups.size)
    }

    @Test
    fun `a nested layout cannot remeasure independently after lock`() = scene(nested = true) { harness ->
        // Only the child is invalidated. The outer window keeps its size throughout.
        fun resizeChild() {
            harness.childWidth.intValue /= 2
            Snapshot.sendApplyNotifications()
            harness.scene.sendPointerEvent(PointerEventType.Move, Offset(10f, 10f))
        }

        resizeChild()
        assertEquals(2, harness.lookups.size)
        harness.session.close()
        harness.scheduler.advanceUntilIdle()
        assertFalse(harness.isContainerOpen())
        resizeChild()
        harness.frame()
        assertEquals(2, harness.lookups.size)
    }

    private class Harness(
        val scheduler: TestCoroutineScheduler,
        val nested: Boolean,
    ) {
        val childWidth = mutableIntStateOf(WIDTH)
        val session = testVaultSession { scoped { Service() } }
        private val container = checkNotNull(session.resolve { this })
        lateinit var scene: ImageComposeScene
        var beforeMeasure: (() -> Unit)? = null

        /** The width of the window at each lookup. */
        val lookups = mutableListOf<Dp>()
        var disposedWhileScopeOpen = false
        private var time = 0L
        private var width = WIDTH

        fun resize() {
            width *= 2
            scene.constraints = Constraints.fixed(width, HEIGHT)
        }

        fun isContainerOpen() = !container.closed

        fun frame() {
            time += FRAME_NANOS
            scene.render(time).close()
        }
    }

    private fun scene(
        nested: Boolean = false,
        block: (Harness) -> Unit,
    ) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            render(Harness(dispatcher.scheduler, nested), block)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun render(
        harness: Harness,
        block: (Harness) -> Unit,
    ) {
        ImageComposeScene(WIDTH, HEIGHT, Density(1f)) {
            val gate = Modifier.layout { measurable, constraints ->
                harness.beforeMeasure?.invoke()
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }
            Box(Modifier.fillMaxSize().then(gate)) {
                VaultSessionContent(harness.session) {
                    DisposableEffect(Unit) {
                        onDispose { harness.disposedWhileScopeOpen = harness.isContainerOpen() }
                    }
                    if (harness.nested) {
                        val resizeChild = Modifier.layout { measurable, constraints ->
                            val child = measurable.measure(Constraints.fixed(harness.childWidth.intValue, HEIGHT))
                            layout(constraints.maxWidth, HEIGHT) { child.place(0, 0) }
                        }
                        Box(resizeChild) {
                            BoxWithConstraints {
                                koinInject<Service>()
                                harness.lookups += maxWidth
                            }
                        }
                    } else {
                        ResponsiveLayout {
                            koinInject<Service>()
                            // Read the size to trigger the same lookup as HomeScreenContent.
                            harness.lookups += maxWidth
                        }
                    }
                }
            }
        }.use { scene ->
            harness.scene = scene
            repeat(3) { harness.frame() }
            assertEquals(1, harness.lookups.size)
            block(harness)
        }
    }

    private class Service

    private companion object {
        const val WIDTH = 200
        const val HEIGHT = 400
        const val FRAME_NANOS = 16_000_000L
    }
}
