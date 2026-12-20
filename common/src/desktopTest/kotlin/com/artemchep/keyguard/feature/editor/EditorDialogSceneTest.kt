@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.editor

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import com.artemchep.keyguard.feature.editor.ui.EditorDialog
import com.artemchep.keyguard.feature.editor.ui.EditorReviewDialog
import com.artemchep.keyguard.feature.editor.ui.editorNotice
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.keyboardScene
import com.artemchep.keyguard.ui.mouseClick
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.withScene
import com.artemchep.keyguard.ui.wizard.WizardPreview
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

class EditorDialogSceneTest {
    @Test
    fun reviewRequiresAChoiceAndEscapeCancelsWithoutApplying() {
        val events = mutableListOf<String>()
        val dialog = EditorReview.Dialog(
            id = "review",
            items = listOf(EditorReview.Item("title", "Name", "Draft", "Stored", true, null, false, null)),
            choose = { field, choice ->
                assertEquals(ConflictChoice.UseLatest, choice)
                events += field
            },
            cancel = { events += "cancel" },
            applyToken = null,
            apply = null,
        )
        withScene({ EditorReviewDialog(dialog) }) {
            advanceTimeBy(400)
            assertTrue(SemanticsProperties.Disabled in nodeWithText("Apply choices").config)
            mouseClick(nodeWithText("Stored").boundsInRoot.center)
            advanceTimeBy(100)
            press(Key.Escape)
            assertEquals(listOf("title", "cancel"), events)
        }
    }

    @Test
    fun returnInReviewStartsOnCancelEvenWhenApplyIsEnabled() {
        val events = mutableListOf<String>()
        val dialog = EditorReview.Dialog(
            id = "review",
            items = listOf(
                EditorReview.Item("title", "Name", "Draft", "Stored", true, ConflictChoice.KeepMine, false, null),
            ),
            choose = { _, _ -> events += "choose" },
            cancel = { events += "cancel" },
            applyToken = "apply",
            apply = { events += "apply" },
        )
        withScene({ EditorReviewDialog(dialog) }) {
            advanceTimeBy(400)
            press(Key.Enter)
            assertEquals(listOf("cancel"), events)
        }
    }

    @Test
    fun shortWindowKeepsTheDiscardWarningAndActionsVisible() {
        val editor = EditorState(dirty = true, answerExit = {})
        SwingUtilities.invokeAndWait {
            keyboardScene(width = 210, height = 210) {
                WizardPreview { EditorDialog(editor) }
            }.use { scene ->
                scene.draw()
                scene.advanceTimeBy(400)
                for (text in listOf("Your unsaved changes will be lost.", "Cancel", "Discard")) {
                    val node = scene.nodeWithText(text)
                    assertTrue(node.size.height > 0, text)
                    assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, text)
                }
            }
        }
    }

    @Test
    fun recoveredDraftShowsAgeAndFileWarningAndOffersDiscard() {
        var requested = false
        val draft = EditorState.RestoredDraft(Clock.System.now(), true) { requested = true }
        withScene({ LazyColumn { editorNotice(EditorState(restoredDraft = draft)) } }) {
            advanceTimeBy(400)
            nodeWithText("Draft restored")
            nodeWithText("Last edited now")
            nodeWithText("Select newly attached files again.")
            clickText("Discard draft")
            assertTrue(requested)
        }
    }

    @Test
    fun discardWrapsBelowTheHeadingWithLargeText() {
        val draft = EditorState.RestoredDraft(Clock.System.now(), false, discard = null)
        SwingUtilities.invokeAndWait {
            keyboardScene(width = 320, height = 480, density = Density(1f, fontScale = 1.5f)) {
                WizardPreview { LazyColumn { editorNotice(EditorState(restoredDraft = draft)) } }
            }.use { scene ->
                scene.draw()
                val time = scene.nodeWithText("Last edited now")
                val action = scene.nodeWithText("Discard draft")
                assertTrue(action.boundsInRoot.top >= time.boundsInRoot.bottom)
                assertEquals(action.size.width.toFloat(), action.boundsInRoot.width)
                assertTrue(SemanticsProperties.Disabled in action.config)
            }
        }
    }

    @Test
    fun resetConfirmationDefaultsToCancel() {
        val answers = mutableListOf<Boolean>()
        withScene({ EditorDialog(EditorState(confirmingReset = true, answerExit = { answers += it })) }) {
            advanceTimeBy(400)
            nodeWithText("Discard draft?")
            press(Key.Enter)
            assertEquals(listOf(false), answers)
        }
    }

    @Test
    fun enterOnOpeningTheDiscardDialogKeepsTheDraft() {
        val answers = mutableListOf<Boolean>()
        withScene({ EditorDialog(EditorState(dirty = true, answerExit = { answers += it })) }) {
            advanceTimeBy(400)
            press(Key.Enter)
            assertEquals(listOf(false), answers)
        }
    }

    @Test
    fun selectingAnIssueDismissesBeforeRequestingFieldFocus() {
        val events = mutableListOf<String>()
        val editor = validationState { events += "dismiss" }
        withScene({ EditorDialog(editor) { events += it } }) {
            advanceTimeBy(400)
            assertFalse(SemanticsActions.OnClick in nodeWithText("Form").config)
            clickText("Expiration")
            assertEquals(listOf("dismiss", "date"), events)
        }
    }

    @Test
    fun enterSkipsTheFormIssueAndGoesToTheFirstField() {
        val events = mutableListOf<String>()
        val editor = validationState { events += "dismiss" }
        withScene({ EditorDialog(editor) { events += it } }) {
            advanceTimeBy(400)
            press(Key.Enter)
            assertEquals(listOf("dismiss", "emails"), events)
        }
    }

    @Test
    fun withoutFieldNavigationTheIssuesAreReadOnlyAndEscapeCloses() {
        var dismissals = 0
        val editor = validationState { dismissals++ }
        withScene({ EditorDialog(editor) }) {
            advanceTimeBy(400)
            assertFalse(SemanticsActions.OnClick in nodeWithText("Recipients").config)
            press(Key.Escape)
            assertEquals(1, dismissals)
        }
    }
}

private fun validationState(dismiss: () -> Unit) = EditorState(
    validationDialog = EditorState.ValidationDialog(
        id = "test",
        errors = listOf(
            ValidationIssue(null, "Form", "Check the form"),
            ValidationIssue("emails", "Recipients", "Enter an email address"),
            ValidationIssue("date", "Expiration", "Check the expiration date"),
        ),
        dismiss = dismiss,
    ),
)
