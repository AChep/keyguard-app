package com.artemchep.keyguard.feature.detail

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class DetailPresentationTest {
    @Test
    fun aReadyProducerStartsBeforeTheNextFrameAndReturningRequiresFreshRows() = compositionTest { composition, frame ->
        val visible = mutableStateOf(true)
        val theme = mutableStateOf(DetailColors(content = Color.Red))
        val owner = MutableStateFlow<DetailPresentation<String>?>(null)
        val palette = MutableStateFlow(DetailColors())
        val rows = MutableSharedFlow<String>()
        val rendered = mutableListOf<String>()
        composition.setContent {
            if (visible.value) {
                val content = owner.collectDetailState(theme.value, "loading")
                SideEffect { rendered += content }
            }
        }
        frame()
        owner.value = DetailPresentation(palette, rows)
        runCurrent()
        // No frame between publishing the producer and the first row subscription.
        assertEquals(1, rows.subscriptionCount.value)
        assertEquals(theme.value, palette.value)
        rows.emit("first")
        frame()
        assertEquals(listOf("loading", "first"), rendered)

        theme.value = DetailColors(content = Color.Blue)
        frame()
        assertEquals(theme.value, palette.value)
        assertEquals("first", rendered.last())

        visible.value = false
        frame()
        assertEquals(0, rows.subscriptionCount.value)
        theme.value = DetailColors(content = Color.Green)
        visible.value = true
        frame()
        assertEquals("loading", rendered.last())
        assertEquals(theme.value, palette.value)
        assertEquals(1, rows.subscriptionCount.value)
        rows.emit("second")
        frame()
        assertEquals("second", rendered.last())

        owner.value = null
        runCurrent()
        frame()
        assertEquals("loading", rendered.last())
        assertEquals(0, rows.subscriptionCount.value)
    }

    @Test
    fun aDetailWithoutAThemeSubscribesAsSoonAsItIsVisible() = compositionTest { composition, frame ->
        val rows = MutableSharedFlow<String>()
        val owner = MutableStateFlow<DetailPresentation<String>?>(DetailPresentation(null, rows))
        val rendered = mutableListOf<String>()
        composition.setContent {
            val content = owner.collectDetailState(null, "loading")
            SideEffect { rendered += content }
        }
        frame()
        assertEquals(1, rows.subscriptionCount.value)
        rows.emit("plain")
        frame()
        assertEquals(listOf("loading", "plain"), rendered)
    }

    private fun compositionTest(block: suspend TestScope.(Composition, () -> Unit) -> Unit) = runTest {
        val clock = BroadcastFrameClock()
        val recomposer = Recomposer(backgroundScope.coroutineContext + clock)
        val runner = backgroundScope.launch(clock) { recomposer.runRecomposeAndApplyChanges() }
        // Start the recomposer before attaching a composition. Starting it invalidates
        // any content that was already attached.
        runCurrent()
        val composition = Composition(NoOpApplier(), recomposer)
        var time = 0L
        try {
            block(composition) {
                Snapshot.sendApplyNotifications()
                runCurrent()
                clock.sendFrame(++time)
                runCurrent()
            }
        } finally {
            composition.dispose()
            recomposer.cancel()
            runner.cancelAndJoin()
        }
    }

    private class NoOpApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(
            index: Int,
            instance: Unit,
        ) = Unit
        override fun insertBottomUp(
            index: Int,
            instance: Unit,
        ) = Unit
        override fun remove(
            index: Int,
            count: Int,
        ) = Unit
        override fun move(
            from: Int,
            to: Int,
            count: Int,
        ) = Unit
        override fun onClear() = Unit
    }
}
