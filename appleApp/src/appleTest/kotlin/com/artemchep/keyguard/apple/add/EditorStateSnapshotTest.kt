package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.editor.EditorReview
import com.artemchep.keyguard.feature.editor.EditorState
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.presentation.editor.ValidationResult
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EditorStateSnapshotTest {
    @Test
    fun typedControlsAndActionIdsAreForwardedToApple() {
        val builder = AddFormSnapshotBuilder(
            model = AddFormModel(
                title = "",
                filePickerIntentFlow = emptyFlow(),
                actions = emptyList(),
                items = emptyList(),
                ownership = null,
                editor = EditorState(),
                onClose = {},
                onSave = null,
            ),
            leContext = LeContext(),
        )
        val number = builder.textField(
            "card.number",
            TextFieldModel(text = ""),
            null,
            false,
            false,
            purpose = EditorTextPurpose.CardNumber,
        )
        assertEquals(AddTextPurpose.CARD_NUMBER, number.purpose)
        var enabled = false
        val toggle = EditorAction(
            id = "reprompt",
            title = "Label",
            selected = true,
            onToggle = { enabled = it },
            onClick = {},
        )
        val other = EditorAction(id = "remove", title = "Label", danger = true, onClick = {})
        val actions = builder.actionList("form", listOf(toggle, other))
        assertEquals(listOf("form:reprompt", "form:remove"), actions.map { it.id })
        assertTrue(actions.first().toggle)
        assertTrue(actions.first().selected)
        assertTrue(actions.last().danger)
        builder.switchHandlers.getValue(actions.first().id)(true)
        assertTrue(enabled)
    }

    @Test
    fun reviewGroupsAndTheirVisibleRowsRemainDistinct() {
        val incoming = EditorChange("field", rowKey = "field.initial.1", member = "text")
        val snapshot = EditorState(
            review = EditorReview("token", setOf("details"), listOf(incoming), {}, null),
        ).toSnapshot()
        assertEquals(1, snapshot.reviewCount)
        assertEquals(listOf("details", "field", "field.initial.1"), snapshot.reviewRowIds)
    }

    @Test
    fun errorsHaveStableTargetsAndOnlyAnExplicitSubmitRequestsPresentation() {
        val validation = ValidationResult(
            listOf(
                ValidationIssue("card.number", "Card number", "Check this", ValidationIssue.Severity.Warning),
                ValidationIssue("title", "Name", "Required"),
                ValidationIssue(null, "Form", "Invalid"),
            ),
        )
        val editor = EditorState(validation = validation, canSubmit = true)
        val initial = editor.toSnapshot()
        assertEquals(null, initial.validationId)
        assertEquals(
            listOf(
                EditorValidationIssueSnapshot("title", "Name", "Required"),
                EditorValidationIssueSnapshot(null, "Form", "Invalid"),
            ),
            initial.validationErrors,
        )
        val dialog = EditorState.ValidationDialog("validation-1", validation.errors) {}
        val submitted = editor.copy(validationDialog = dialog).toSnapshot()
        assertEquals("validation-1", submitted.validationId)
        assertEquals(initial.validationErrors, submitted.validationErrors)
    }

    @Test
    fun onlyAConfirmedDeletionOffersSaveAsNew() {
        val deleted = EditorState(deleted = DeletedItem("a", "id", null))
        assertTrue(deleted.toSnapshot().canSaveAsNew)
        assertFalse(EditorState(unavailable = true).toSnapshot().canSaveAsNew)
        assertFalse(EditorState(retry = {}).toSnapshot().canSaveAsNew)
    }

    @Test
    fun reviewAndExitActionsReflectTheSharedEditor() {
        val editor = EditorState(
            dirty = true,
            review = EditorReview(
                "review-2",
                setOf("title", "login.password"),
                emptyList(),
                {},
                EditorReview.Dialog(
                    "sheet",
                    listOf(
                        EditorReview.Item(
                            "title",
                            "Name",
                            "Local",
                            "Saved",
                            true,
                            ConflictChoice.KeepMine,
                            false,
                            null,
                        ),
                        EditorReview.Item("login.password", "Password", null, null, true, null, true, null),
                    ),
                    { _, _ -> },
                    {},
                    null,
                    null,
                ),
            ),
            exitId = "exit-3",
            answerExit = {},
        )
        val snapshot = editor.toSnapshot()
        assertTrue(snapshot.dirty)
        assertEquals("exit-3", snapshot.exitId)
        assertEquals("review-2", snapshot.reviewToken)
        assertEquals("sheet", snapshot.reviewId)
        assertEquals(2, snapshot.reviewCount)
        assertEquals("Local", snapshot.reviewItems.first().mine)
        assertTrue(snapshot.reviewItems.first().mineSelected)
        assertFalse(snapshot.reviewItems.first().savedSelected)
        assertTrue(snapshot.reviewItems.last().changed)
        assertEquals(null, snapshot.reviewItems.last().saved)
        assertEquals(null, snapshot.applyToken)
        assertFalse(snapshot.toString().contains("Local"))
        assertTrue(editor.copy(saving = true).toSnapshot().saving)
        assertTrue(editor.copy(retry = {}).toSnapshot().canRetry)
    }
}
