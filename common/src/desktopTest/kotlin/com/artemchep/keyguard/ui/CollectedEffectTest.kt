package com.artemchep.keyguard.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

class CollectedEffectTest {
    @Test
    fun changingTheActionUsesTheLatestCallbackWithoutReplayingTheCurrentValue() {
        val flow = MutableStateFlow("first")
        val events = mutableListOf<String>()
        var target by mutableStateOf("old")
        withScene(
            content = {
                val label = target
                CollectedEffect(flow) { events += "$label:$it" }
            },
        ) {
            target = "new"
            draw()
            flow.value = "second"
            draw()

            assertEquals(listOf("old:first", "new:second"), events)
        }
    }
}
