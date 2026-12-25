@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativePersonDevice
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAlternative
import com.artemchep.keyguard.test.MediumDateFormatter
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Instant

class NativeReviewSceneTest {
    @Test
    fun `the confirmation remains reachable below a long device name`() {
        val id = Id.of(byteArrayOf(1))
        val device = NativePersonDevice(id, active = true, label = "Work laptop ".repeat(20))
        val author = NativePerson(
            id = id,
            name = null,
            isHost = false,
            isOwn = false,
            active = false,
            devices = listOf(device),
            grants = emptyList(),
        )
        val state = NativeReviewState.Conflicts(
            fields = emptyList(),
            people = mapOf(id to author),
            names = emptyMap(),
            refresh = {},
            dates = MediumDateFormatter,
            resolve = null,
        )
        val version = NativeAlternative(id, id, id, Instant.fromEpochMilliseconds(0), deleted = true, json = null)
        withScene({
            Box(Modifier.size(300.dp, 120.dp)) {
                ReviewConfirmationContent(version, state, current = false)
            }
        }) {
            assertTrue(mergedNodes().flatMap { it.texts() }.any { it.startsWith("Unnamed person") })
            val body = mergedNodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            val scroll = body.config[SemanticsActions.ScrollBy].action!!
            assertTrue(scroll(0f, body.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()))
            advanceTimeBy(1_000)
            val prompt = nodeWithText(
                "Save this version as a new change? Other devices will receive it when they sync.",
            )
            assertTrue(prompt.boundsInRoot.height > 0f)
            assertTrue(prompt.boundsInRoot.bottom <= body.boundsInRoot.bottom)
        }
    }
}
