package com.artemchep.keyguard.feature.auth.keyguard

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import com.artemchep.keyguard.feature.auth.keyguard.pairing.turn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The turn of a busy route waits while the system runs animations in no time, and goes on after. */
class PairingTurnTest {
    /** A duration scale that snapshot observers see change, as the one of Android does. */
    private class Scale(scale: Float) : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(scale)
    }

    /** A frame every 16 ms of the test's time; counts the frames asked for. */
    private class Frames(
        private val scope: TestScope,
    ) : MonotonicFrameClock {
        var count = 0

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            delay(FRAME_MILLIS)
            count++
            return onFrame(scope.testScheduler.currentTime * NANOS_PER_MILLI)
        }
    }

    @Test
    fun `the turn asks for no frames while animations take no time, and turns once they do`() = runTest {
        val scale = Scale(0f)
        val frames = Frames(this)
        val turn = Animatable(0f)
        val job = launch(scale + frames) {
            turn.turn(durationMillis = 1_000)
        }
        advanceTimeBy(5_000)
        assertEquals(0, frames.count)
        assertEquals(0f, turn.value)

        Snapshot.withMutableSnapshot {
            scale.scaleFactor = 1f
        }
        advanceTimeBy(500)
        assertTrue(frames.count > 0)
        assertTrue(turn.value > 0f, "turned to ${turn.value}")
        job.cancel()
    }

    private companion object {
        const val FRAME_MILLIS = 16L

        const val NANOS_PER_MILLI = 1_000_000L
    }
}
