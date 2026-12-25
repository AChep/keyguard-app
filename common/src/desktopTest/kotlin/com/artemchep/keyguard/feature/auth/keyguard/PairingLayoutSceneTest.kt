@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.keyguard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingDoneActions
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingSasDigits
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.test.Test
import kotlin.test.assertTrue

class PairingLayoutSceneTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `animated digits get equal space on a narrow screen`() {
        val digits = "123456"
        val dispatcher = UnconfinedTestDispatcher()
        withScene({ PairingSasDigits(Modifier.width(272.dp), sas = digits) }, coroutineContext = dispatcher) {
            dispatcher.scheduler.advanceTimeBy(1_000)
            advanceTimeBy(1_500)
            val widths = digits.map { textNode(it.toString()).boundsInRoot.width }
            assertTrue(widths.min() > 0f && widths.max() - widths.min() <= 1f, widths.toString())
        }
    }

    @Test
    fun `a long secondary action keeps Done in reach at large text sizes`() {
        val another = "Weiteres Gerät verknüpfen"
        var done = false
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                Box(Modifier.width(320.dp)) {
                    PairingDoneActions(another, onSecondary = {}, onDone = { done = true })
                }
            }
        }) {
            val button = textNode("Done")
            assertWhole(button)
            assertTrue(button.boundsInRoot.top >= textNode(another).boundsInRoot.bottom)
            clickText("Done")
            assertTrue(done)
        }
    }
}
