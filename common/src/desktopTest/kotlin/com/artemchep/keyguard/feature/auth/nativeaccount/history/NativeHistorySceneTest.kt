@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.history

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.wheelScrollDown
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeHistorySceneTest {
    @Test
    fun keyboardRevealsTheEditingTimeAndChangingRowsCollapsesThePreviousDetails() {
        val state = mutableStateOf<NativeHistoryState>(content())
        withScene({ NativeHistoryContent(state.value) }) {
            nodeWithText("Change history")
            val first = nodeWithText("Marta")
            assertTrue("Received 10:42" in first.texts())
            assertTrue("Tablet" in first.texts())
            assertTrue("Only you" in nodeWithText("You").texts())
            assertNull(nodeWithTextOrNull("Time on editing device"))
            assertNull(nodeWithTextOrNull("Removed · Link"))
            repeat(5) { if ("Marta" !in focusedTexts()) press(Key.Tab) }
            press(Key.Enter)
            advanceTimeBy(350)
            nodeWithText("Time on editing device")
            nodeWithText("Removed · Link")
            nodeWithText("Dec 25, 2026, 10:36")
            assertTrue(nodeWithText("Marta").config.contains(SemanticsActions.Collapse))
            click("You")
            assertNull(nodeWithTextOrNull("Removed · Link"))
            assertNull(nodeWithTextOrNull("Dec 25, 2026, 10:36"))
            nodeWithText("Dec 28, 2026, 09:10")
            state.value = NativeHistoryState.Restricted
            advanceTimeBy(350)
            assertNull(nodeWithTextOrNull("Marta"))
            assertNull(nodeWithTextOrNull("Trip"))
            assertNull(nodeWithTextOrNull("Time on editing device"))
            nodeWithText("These details are no longer available. If you still have access, reopen the item.")
        }
    }

    @Test
    fun receivingAnEditAtTheTopKeepsTheVisibleOlderRowInPlace() {
        fun history(start: Int): NativeHistoryState.Content {
            val rows = (start..30).map { i ->
                NativeHistoryState.Row(
                    "event-$i", "You", null, true, "Tablet", false, "10:42", "10:39", "Edit $i", emptyList(),
                )
            }
            val day = NativeHistoryState.Day("1", "Dec 28, 2026", rows)
            return NativeHistoryState.Content("Home", null, false, listOf(day))
        }
        val state = mutableStateOf(history(1))
        withScene({ NativeHistoryContent(state.value) }) {
            wheelScrollDown(Offset(320f, 500f), steps = 2)
            val visible = mergedNodes().first { node ->
                node.boundsInRoot.top in 125f..500f && node.texts().any { it.startsWith("Edit ") }
            }
            val label = visible.texts().single { it.startsWith("Edit ") }
            assertTrue(label != "Edit 1")
            val top = visible.boundsInRoot.top
            state.value = history(0)
            advanceTimeBy(400)
            assertEquals(top, nodeWithText(label).boundsInRoot.top, 1f)
        }
    }

    @Test
    fun aFailedPageKeepsItsRowsAndRetriesOnlyOlderChanges() {
        var loads = 0
        var retries = 0
        val state = mutableStateOf<NativeHistoryState>(content(NativeHistoryState.More.Ready { loads++ }))
        withScene({ NativeHistoryContent(state.value) }) {
            nodeWithText("Some earlier changes haven’t arrived yet.")
            click("Show more")
            assertEquals(1, loads)
            state.value = content(NativeHistoryState.More.Failed { retries++ })
            advanceTimeBy(350)
            nodeWithText("Marta")
            nodeWithText("Couldn’t load older changes")
            click("Retry")
            assertEquals(1, retries)
            state.value = NativeHistoryState.Failed { retries++ }
            advanceTimeBy(350)
            assertNull(nodeWithTextOrNull("Marta"))
            nodeWithText("Couldn’t load change history")
            click("Retry")
            assertEquals(2, retries)
            state.value = NativeHistoryState.Content("Trip", null, false, emptyList())
            advanceTimeBy(350)
            nodeWithText("No changes on this device.")
            assertNull(nodeWithTextOrNull("Show more"))
        }
    }

    private fun ImageComposeScene.click(text: String) {
        assertTrue(nodeWithText(text).config[SemanticsActions.OnClick].action!!())
        advanceTimeBy(350)
    }

    private fun content(more: NativeHistoryState.More? = null): NativeHistoryState.Content {
        val rows = listOf(
            NativeHistoryState.Row(
                "first", "Marta", NativePersonAvatar("MA", "m"), true, "Tablet", false, "10:42",
                "Dec 25, 2026, 10:36", "Changed · Password, Notes · 1 more change", listOf("Removed · Link"),
            ),
            NativeHistoryState.Row(
                "second", "You", null, true, "Phone", true, "09:13", "Dec 28, 2026, 09:10",
                "Changed · Favorite status", emptyList(),
            ),
        )
        val day = NativeHistoryState.Day("1", "Dec 28, 2026", rows)
        return NativeHistoryState.Content("Trip", null, more != null, listOf(day), more)
    }
}
