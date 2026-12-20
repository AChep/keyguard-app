package com.artemchep.keyguard.presentation.editor

import kotlin.test.Test

private data class TextSendInput(
    val title: String,
    val text: String,
    val hidden: Boolean,
    val note: String,
) {
    override fun toString() = "TextSendInput([redacted])"
}

private val sendGroups = listOf(
    editGroup("title", TextSendInput::title) { copy(title = it) },
    editGroup("text.text", TextSendInput::text) { copy(text = it) },
    editGroup("text.hidden_by_default", TextSendInput::hidden) { copy(hidden = it) },
    editGroup("options.note", TextSendInput::note) { copy(note = it) },
)

private class FakeForm(var input: TextSendInput) : EditorForm<TextSendInput> {
    var replacements = 0
    override fun capture() = input
    override fun applyChanges(
        before: TextSendInput,
        after: TextSendInput,
    ) {
        check(before == input)
        input = after
        replacements++
    }
    fun validate(input: TextSendInput) = if (input.title.isNotBlank()) {
        ValidationResult()
    } else {
        ValidationResult(
            listOf(ValidationIssue("title", "Name", "Invalid")),
        )
    }
}

class EditorSessionTest {
    private val initial = TextSendInput("A", "body", false, "note")
    private fun runCase(block: EditorSession<TextSendInput, Int>.(FakeForm) -> Unit) {
        val form = FakeForm(initial)
        EditorSession(form, VersionedInput(initial, 1), sendGroups, form::validate).block(form)
    }

    @Test
    fun resetDropsRecoveredConflictsAndNewChangesAgainstLatestVersion() = runCase { f ->
        f.input = initial.copy(title = "recovered")
        observe(VersionedInput(initial, 2), RestoredEdits(setOf("title"), setOf("title")))
        val stale = review
        f.input = f.input.copy(note = "new")
        val latest = initial.copy(title = "synced", text = "latest")
        observe(VersionedInput(latest, 3))
        resetToLatest()
        check(f.input == latest && conflicts.isEmpty() && exit() == ExitDecision.Allow)
        applyChoices(stale, mapOf("title" to ConflictChoice.KeepMine))
        f.input = latest.copy(text = "next edit")
        check(status.editedGroups == setOf("text.text"))
        check(beginSave()?.version == 3)
    }

    @Test
    fun recoverStaleDraftWithLocalValueEqualToOldRoute() = runCase { f ->
        val now = initial.copy(title = "newer", text = "remote")
        observe(VersionedInput(now, 3), RestoredEdits(setOf("title"), setOf("title")))
        check(f.input == now.copy(title = "A"))
        check(status.editedGroups == setOf("title"))
        check(conflicts == listOf("title") && beginSave() == null)
        val stale = review
        observe(VersionedInput(now.copy(title = "newest"), 4))
        applyChoices(stale, mapOf("title" to ConflictChoice.UseLatest))
        check(beginSave() == null)
        applyChoices(review, mapOf("title" to ConflictChoice.KeepMine))
        check(beginSave()?.version == 4)
    }

    @Test
    fun recoveryKeepsUnresolvedChoicesEvenWhenTheNewVersionWasCheckpointed() = runCase { f ->
        f.input = initial.copy(text = "draft", note = "other")
        observe(VersionedInput(initial, 1), RestoredEdits(setOf("text.text", "options.note"), setOf("text.text")))
        check(conflicts == listOf("text.text"))
        check(exit() == ExitDecision.Confirm)
        applyChoices(review, mapOf("text.text" to ConflictChoice.UseLatest))
        check(f.input == initial.copy(note = "other"))
        check(beginSave()?.input == f.input)
    }

    @Test
    fun verifiedRecoveryRebasesCleanControlsAndRecognizesConvergence() = runCase { f ->
        f.input = initial.copy(note = "mine")
        observe(VersionedInput(initial.copy(title = "latest"), 3), RestoredEdits(setOf("options.note"), emptySet()))
        check(canSave && f.input == initial.copy(title = "latest", note = "mine"))
        observe(VersionedInput(f.input, 4))
        check(!dirty && exit() == ExitDecision.Allow)
    }

    @Test
    fun restoredCleanFieldsDoNotTurnIntoEditsWhenAnotherWriterReverts() = runCase { f ->
        f.input = initial.copy(title = "previously synced", note = "mine")
        observe(VersionedInput(initial, 3), RestoredEdits(setOf("options.note"), setOf("options.note")))
        check(f.input == initial.copy(note = "mine"))
        check(conflicts == listOf("options.note"))
    }

    @Test
    fun changesWhileWaitingForTheFirstReadSurviveAndStillDetectConflicts() = runCase { f ->
        f.input = initial.copy(text = "fresh", note = "recovered")
        val restored = RestoredEdits(setOf("options.note"), emptySet())
        observe(VersionedInput(initial.copy(text = "remote"), 4), restored, preserve = setOf("text.text"))
        check(f.input.text == "fresh" && f.input.note == "recovered")
        check(conflicts == listOf("text.text"))
        applyChoices(review, mapOf("text.text" to ConflictChoice.KeepMine))
        check(beginSave()?.input == f.input)
    }

    @Test
    fun editAndUndoBeforeAnyRender() = runCase { f ->
        check(exit() == ExitDecision.Allow)
        f.input = initial.copy(note = "other")
        check(exit() == ExitDecision.Confirm)
        f.input = initial
        check(exit() == ExitDecision.Allow)
    }

    @Test
    fun disjointChangesAndSave() = runCase { f ->
        f.input = initial.copy(note = "mine")
        observe(VersionedInput(initial.copy(title = "B"), 2))
        check(f.input == initial.copy(title = "B", note = "mine"))
        check(conflicts.isEmpty() && dirty)
        check(status.changes == listOf(EditorChange("options.note")))
        val submitted = checkNotNull(beginSave())
        check(submitted.input == f.input && submitted.version == 2)
        saved()
        check(status.changes.isEmpty())
    }

    @Test
    fun customReconciliationReceivesTheAcceptedBaseAndPreservesOtherGroups() {
        val form = FakeForm(initial)
        val text = EditGroup<TextSendInput>(
            id = "text.text",
            same = { a, b -> a.text == b.text },
            take = { into, from -> into.copy(text = from.text) },
            reconcile = { base, draft, incoming ->
                if (incoming.text.startsWith(base.text)) {
                    draft.copy(text = draft.text + incoming.text.removePrefix(base.text))
                } else {
                    null
                }
            },
        )
        val groups = sendGroups.filterNot { it.id == text.id } + text
        val session = EditorSession(form, VersionedInput(initial, 1), groups, form::validate)
        form.input = initial.copy(text = "mine")
        session.observe(VersionedInput(initial.copy(title = "new", text = "body1"), 2))
        session.observe(VersionedInput(initial.copy(title = "new", text = "body12"), 3))
        check(session.canSave && session.dirty)
        check(form.input == initial.copy(title = "new", text = "mine12"))
        session.observe(VersionedInput(initial.copy(title = "new", text = "other"), 4))
        check(session.conflicts == listOf(text.id) && session.beginSave() == null)
        check(form.input.text == "mine12")
    }

    @Test
    fun reviewSourcesBeforeApplyingDerivedValuesAndResolvingLocalConflicts() {
        val form = FakeForm(initial)
        val session = EditorSession(
            form,
            VersionedInput(initial, 1),
            sendGroups,
            form::validate,
            reviewBeforeRebase = "title",
        )
        session.observe(VersionedInput(initial.copy(title = "first", text = "from source"), 2))
        check(!session.canSave && session.exit() == ExitDecision.Confirm)
        check(form.input == initial && session.conflicts == listOf("title"))
        val old = session.review
        form.input = form.input.copy(note = "local")
        session.observe(VersionedInput(initial.copy(title = "second", text = "latest", note = "remote"), 3))
        session.applyChoices(old, mapOf("title" to ConflictChoice.UseLatest))
        session.applyChoices(session.review, mapOf("title" to ConflictChoice.KeepMine))
        session.applyChoices(session.review, mapOf("options.note" to ConflictChoice.UseLatest))
        check(session.conflicts == listOf("title") && form.input == initial.copy(note = "local"))
        session.applyChoices(session.review, mapOf("title" to ConflictChoice.UseLatest))
        check(form.input == initial.copy(title = "second", text = "latest", note = "local"))
        check(session.conflicts == listOf("options.note") && session.beginSave() == null)
        session.applyChoices(session.review, mapOf("options.note" to ConflictChoice.KeepMine))
        check(session.beginSave()?.version == 3)
    }

    @Test
    fun metadataOnly() = runCase { f ->
        f.input = initial.copy(note = "mine")
        observe(VersionedInput(initial, 2))
        check(f.replacements == 0 && dirty && beginSave()?.version == 2)
    }

    @Test
    fun typingTheSavedValueClearsReviewWithoutWritingTheControl() = runCase { f ->
        f.input = initial.copy(title = "mine")
        val saved = initial.copy(title = "saved")
        observe(VersionedInput(saved, 2))
        f.input = saved
        check(!status.canSave) // Status reads alone are pure.
        reconcileLocal(f.input)
        check(status.canSave && exit() == ExitDecision.Allow && !dirty && f.replacements == 0)
        check(beginSave()?.version == 2)
    }

    @Test
    fun revertedTextIsNotReplacedDuringCompositionButCommitsOnSubmit() = runCase { f ->
        f.input = initial.copy(title = "mine", note = "other")
        observe(VersionedInput(initial.copy(title = "saved"), 2))
        f.input = f.input.copy(title = initial.title)
        reconcileLocal(f.input)
        observe(VersionedInput(initial.copy(title = "saved", hidden = true), 3))
        check(f.input.title == initial.title && conflicts == listOf("title"))
        check(beginSave()?.input == initial.copy(title = "saved", hidden = true, note = "other"))
    }

    @Test
    fun matchingTextDoesNotApproveUnverifiedRecovery() = runCase { f ->
        f.input = initial.copy(title = "mine")
        observe(VersionedInput(initial, 2), RestoredEdits(setOf("title"), setOf("title")))
        f.input = initial
        reconcileLocal(f.input)
        check(beginSave() == null && exit() == ExitDecision.Confirm)
    }

    @Test
    fun repeatedReadsAndMixedChoicesPreserveIndependentFields() {
        val random = kotlin.random.Random(812)
        repeat(300) {
            runCase { f ->
                val mine = initial.copy(title = "mine", note = "local", text = random.nextInt().toString())
                val saved = initial.copy(title = "theirs", note = "remote", hidden = random.nextBoolean())
                f.input = mine
                observe(VersionedInput(saved, 2))
                val count = f.replacements
                repeat(random.nextInt(1, 9)) { observe(VersionedInput(saved, 3)) }
                check(f.replacements == count && beginSave() == null)
                val title = ConflictChoice.entries.random(random)
                val note = ConflictChoice.entries.random(random)
                applyChoices(review, mapOf("title" to title, "options.note" to note))
                val expected = mine.copy(
                    title = if (title == ConflictChoice.KeepMine) mine.title else saved.title,
                    note = if (note == ConflictChoice.KeepMine) mine.note else saved.note,
                    hidden = saved.hidden,
                )
                check(beginSave()?.input == expected)
            }
        }
    }

    @Test
    fun independentConvergence() = runCase { f ->
        f.input = initial.copy(note = "same")
        observe(VersionedInput(f.input, 2))
        check(f.replacements == 0 && !dirty && conflicts.isEmpty())
        check(status.changes.isEmpty())
    }

    @Test
    fun repeatedConflictStaleChoiceAndKeep() = runCase { f ->
        f.input = initial.copy(note = "mine")
        observe(VersionedInput(initial.copy(note = "theirs"), 2))
        check(conflicts == listOf("options.note") && beginSave() == null)
        check(status.incoming["options.note"] == listOf(EditorChange("options.note")))
        check("title" !in status.incoming)
        val old = review
        observe(VersionedInput(initial.copy(note = "newer"), 3))
        applyChoices(old, mapOf("options.note" to ConflictChoice.UseLatest))
        check(conflicts.isNotEmpty() && f.input.note == "mine")
        applyChoices(review, mapOf("options.note" to ConflictChoice.KeepMine))
        check(dirty && conflicts.isEmpty() && beginSave()?.version == 3)
    }

    @Test
    fun useLatestRetainsUnrelatedEdits() = runCase { f ->
        f.input = initial.copy(note = "mine", text = "other")
        observe(VersionedInput(initial.copy(note = "theirs"), 2))
        applyChoices(review, mapOf("options.note" to ConflictChoice.UseLatest))
        check(f.input == initial.copy(note = "theirs", text = "other") && dirty)
    }

    @Test
    fun remoteRevertRemovesConflict() = runCase { f ->
        f.input = initial.copy(note = "mine")
        observe(VersionedInput(initial.copy(note = "theirs"), 2))
        observe(VersionedInput(initial, 3))
        check(dirty && conflicts.isEmpty() && beginSave()?.version == 3)
    }

    @Test
    fun missingTarget() = runCase { f ->
        f.input = initial.copy(note = "mine")
        observe(null)
        check(beginSave() == null && exit() == ExitDecision.Confirm)
    }

    @Test
    fun gateOwnUpdateAndClose() = runCase { f ->
        f.input = initial.copy(title = "mine")
        check(beginSave()?.input == f.input && beginSave() == null && exit() == ExitDecision.Wait)
        observe(VersionedInput(f.input, 2))
        saved()
        check(exit() == ExitDecision.Allow && beginSave() == null)
    }

    @Test
    fun failureWithNewerInput() = runCase { f ->
        f.input = initial.copy(note = "mine")
        check(beginSave() != null)
        failed(VersionedInput(initial.copy(note = "theirs"), 3))
        check(beginSave() == null && conflicts.size == 1 && exit() == ExitDecision.Confirm)
    }

    @Test
    fun invalidInputStillDirty() = runCase { f ->
        f.input = initial.copy(title = "")
        check(!status.canSave && !status.canSubmit)
        check(status.validation.error("title") == "Invalid")
        check(beginSave() == null && exit() == ExitDecision.Confirm)
    }

    @Test
    fun submitPolicyAllowsExplainingErrorsButCannotBypassValidationOrConflicts() {
        val form = FakeForm(initial)
        val editor = EditorSession(
            form,
            VersionedInput(initial, 1),
            sendGroups,
            form::validate,
            ValidationPolicy.ShowErrorsOnSubmit,
        )
        check(editor.status.canSave)
        form.input = initial.copy(title = "")
        check(editor.beginSave() == null)
        check(editor.status.canSubmit && !editor.status.canSave)
        editor.observe(VersionedInput(initial.copy(title = "Remote"), 2))
        check(!editor.status.canSubmit && editor.beginSave() == null)
        editor.applyChoices(editor.review, mapOf("title" to ConflictChoice.UseLatest))
        check(editor.status.canSave && editor.beginSave()?.version == 2)
    }

    @Test
    fun warningsAllowSubmissionUnderEitherPolicy() {
        val warning = ValidationIssue("title", "Name", "Check", ValidationIssue.Severity.Warning)
        for (policy in ValidationPolicy.entries) {
            val editor = EditorSession(
                FakeForm(initial),
                VersionedInput(initial, 1),
                sendGroups,
                { ValidationResult(listOf(warning)) },
                policy,
            )
            check(editor.status.validation.issues.single() == warning)
            check(editor.status.validation.errors.isEmpty())
            check(editor.status.canSubmit && editor.beginSave()?.input == initial)
        }
    }

    @Test
    fun failedSaveWithSameVersionAllowsRetry() = runCase { f ->
        f.input = initial.copy(title = "mine")
        check(beginSave() != null)
        failed(VersionedInput(initial, 1))
        check(dirty && beginSave()?.input == f.input)
    }

    @Test
    fun partialReviewIsRejectedAndAllChoicesAreAppliedTogether() = runCase { f ->
        f.input = initial.copy(title = "T", note = "local")
        observe(VersionedInput(initial.copy(title = "New", note = "stored"), 2))
        check(conflicts.toSet() == setOf("title", "options.note"))
        applyChoices(review, mapOf("title" to ConflictChoice.UseLatest))
        check(conflicts.size == 2 && !canSave && f.replacements == 0)
        applyChoices(review, mapOf("title" to ConflictChoice.UseLatest, "options.note" to ConflictChoice.KeepMine))
        check(f.replacements == 1)
        check(canSave && f.input == initial.copy(title = "New", note = "local"))
    }

    @Test
    fun exitActionsRequireTheRightConfirmationExactlyOnce() = runCase { f ->
        val gate = ExitGate()
        var closed = 0
        f.input = initial.copy(note = "mine")
        gate.request(exit()) { closed++ }
        val first = checkNotNull(gate.question)
        gate.request(exit()) { error("duplicate") }
        gate.answer(first, false)
        check(closed == 0 && gate.question == null)
        gate.request(exit()) { closed++ }
        val second = checkNotNull(gate.question)
        gate.answer(first, true)
        check(closed == 0 && gate.question == second)
        gate.answer(second, true)
        gate.answer(second, true)
        check(closed == 1 && gate.question == null)
    }

    @Test
    fun metadataDoesNotInvalidateAPendingChoice() = runCase { f ->
        f.input = initial.copy(note = "mine")
        val other = initial.copy(note = "new")
        observe(VersionedInput(other, 2))
        val seen = review
        observe(VersionedInput(other, 3))
        applyChoices(seen, mapOf("options.note" to ConflictChoice.KeepMine))
        check(beginSave()?.version == 3)
    }

    @Test
    fun refreshOnAnUntouchedItemUpdatesTheBaseline() = runCase { f ->
        val updated = initial.copy(title = "B", hidden = true)
        observe(VersionedInput(updated, 2))
        check(f.input == updated && !dirty && exit() == ExitDecision.Allow)
    }

    @Test
    fun failedRefreshAllowsLeavingAndALaterReadRestoresSave() = runCase { f ->
        f.input = initial.copy(title = "mine")
        check(beginSave() != null)
        failed(fresh = null)
        check(exit() == ExitDecision.Confirm && !canSave)
        observe(VersionedInput(initial.copy(note = "latest"), 2))
        check(canSave && f.input == initial.copy(title = "mine", note = "latest"))
    }

    @Test
    fun exactlyOneGroupCoversEachInputInTheFixture() = runCase {
        val other = TextSendInput("B", "new", true, "different")
        check(sendGroups.fold(initial) { d, g -> g.take(d, other) } == other)
        for (g in sendGroups) {
            val changed = g.take(initial, other)
            check(sendGroups.filterNot { it.same(initial, changed) } == listOf(g))
        }
    }
}
