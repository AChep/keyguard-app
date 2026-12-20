package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditGroup
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorForm
import com.artemchep.keyguard.presentation.editor.EditorPhase
import com.artemchep.keyguard.presentation.editor.EditorSession
import com.artemchep.keyguard.presentation.editor.EditorSessionStatus
import com.artemchep.keyguard.presentation.editor.ExitDecision
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.presentation.editor.ValidationPolicy
import com.artemchep.keyguard.presentation.editor.ValidationResult
import com.artemchep.keyguard.presentation.editor.VersionedInput
import com.artemchep.keyguard.res.*
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Instant
import kotlin.uuid.Uuid

data class EditorState(
    val dirty: Boolean = false,
    val changes: List<EditorChange> = emptyList(),
    val saving: Boolean = false,
    /** Whether a write could start with the currently published input. */
    val canSave: Boolean = false,
    /** Enables the submit action, which may open a validation dialog instead. */
    val canSubmit: Boolean = canSave,
    val validation: ValidationResult = ValidationResult(),
    val validationDialog: ValidationDialog? = null,
    val unavailable: Boolean = false,
    val deleted: DeletedItem? = null,
    val checking: Boolean = false,
    val retry: (() -> Unit)? = null,
    val review: EditorReview? = null,
    val saveFeedback: SaveFeedback? = null,
    val restoredDraft: RestoredDraft? = null,
    val confirmingReset: Boolean = false,
    val discardingDraft: Boolean = false,
    val exitId: String? = null,
    val answerExit: ((Boolean) -> Unit)? = null,
    val requestExit: (() -> Unit) -> Unit = { it() },
) {
    data class RestoredDraft(
        val updatedAt: Instant,
        val reselectFiles: Boolean,
        val discard: (() -> Unit)?,
    )

    class ValidationDialog(
        val id: String,
        val errors: List<ValidationIssue>,
        val dismiss: () -> Unit,
    )

    enum class SaveFeedback { SaveAgain, AlreadyCurrent }
}

/** One owner for keyboard, toolbar and native sheet actions. A null source denotes creation. */
internal class EditorController<D : Any, V : Any>(
    private val scope: RememberStateFlowScope,
    private val form: EditorForm<D>,
    initial: D,
    private val groups: List<EditGroup<D>>,
    changes: Flow<*>,
    private val source: Flow<EditorRead<D, V>?>?,
    review: EditorReviewConfig<D>,
    validate: (D) -> ValidationResult,
    policy: ValidationPolicy = ValidationPolicy.DisableSave,
    private val recovery: EditorRecovery<D, V>? = null,
    private val proposals: Set<String> = emptySet(),
) {
    private val owner = Uuid.random()
    private val lock = SynchronizedObject()
    private val session = EditorSession<D, V?>(
        form,
        VersionedInput(initial, null),
        groups,
        validate,
        policy,
        review.prerequisite,
    )
    private var validationSequence = 0L
    private var validationId: String? = null
    private var opened = recovery?.draft?.restored?.let { form.capture() }
    private val copies = DeletedItemCopyGuard()
    private var reading = source != null
    private var readFailed = false
    private var observation: Job? = null
    private var generation = 0L
    private val feedback = EditorSaveFeedback(scope)
    private val workflow = ReviewWorkflow(
        owner.toString(),
        session,
        groups,
        review,
        ::reviewAction,
    )
    val state = MutableStateFlow(EditorState())
    private var discardingDraft = false
    private val exit = EditorExit(
        scope = scope,
        decision = { if (discardingDraft) ExitDecision.Wait else session.exit() },
        lock = lock,
        draft = recovery?.draft,
    ) { publish() }

    init {
        scope.screenScope.coroutineContext[Job]?.invokeOnCompletion {
            synchronized(lock) {
                workflow.reset()
                state.value = EditorState()
            }
        }
        publish()
        if (source != null) observe()
        scope.screenScope.launch(Dispatchers.Main.immediate) {
            changes.collect { synchronized(lock) { publish() } }
        }
    }

    private fun observe() {
        val current = ++generation
        observation?.cancel()
        observation = scope.screenScope.launch(Dispatchers.Main.immediate) {
            source?.catch { error ->
                error.throwIfFatalOrCancellation()
                synchronized(lock) {
                    if (current == generation) {
                        readFailed = true
                        reading = false
                        publish()
                    }
                }
            }?.collect { read ->
                synchronized(lock) {
                    if (current == generation) {
                        reading = false
                        readFailed = false
                        copies.observe(read)
                        val next = read?.current
                        val restored = next?.let { recovery?.verify(it.version) }
                        val preserve = if (restored != null) pendingEdits() else emptySet()
                        session.observe(next?.let { VersionedInput(it.input, it.version) }, restored, preserve)
                        publish()
                    }
                }
            }
        }
    }

    // A late database read must not roll back a new autofill proposal or keystrokes.
    private fun pendingEdits(): Set<String> {
        val initial = opened ?: return proposals
        opened = null
        val local = form.capture()
        return proposals + groups.filterNot { it.same(initial, local) }.map { it.id }
    }

    private fun retry() = synchronized(lock) {
        reading = true
        readFailed = false
        publish()
        observe()
    }

    private val canInteract
        get() = scope.screenScope.isActive && !reading && !readFailed && !exit.pending && !discardingDraft

    private val hasVerifiedSource get() = !reading && !readFailed && session.available

    private val deleted get() = copies.offer.takeUnless { reading || readFailed }
    private val canCopy get() = deleted != null && session.phase == EditorPhase.Editing && form.readyToSave
    private val unavailable get() = !reading && !session.available && deleted == null
    private val editing get() = canInteract && validationId == null && session.phase == EditorPhase.Editing

    private fun publish() {
        if (!scope.screenScope.isActive) return
        val input = form.capture()
        val verified = hasVerifiedSource
        if (verified) session.reconcileLocal(input)
        val status = session.status(input)
        if (verified && !discardingDraft && session.phase == EditorPhase.Editing) {
            session.version?.let { recovery?.update(input, it, status) }
        }
        val active = canInteract
        val review = workflow.render(input, status, active && session.available)
        if (!reading) feedback.refresh(status, readFailed, deleted, session.available)
        val dialog = validationDialog(status, active)
        state.value = EditorState(
            dirty = status.dirty,
            changes = status.changes,
            saving = session.phase != EditorPhase.Editing,
            canSave = active && status.canSave,
            canSubmit = editing && (status.canSubmit || canCopy),
            validation = status.validation,
            validationDialog = dialog,
            unavailable = unavailable,
            deleted = deleted,
            checking = reading,
            retry = if (readFailed) ::retry else null,
            review = review,
            saveFeedback = feedback.current.takeIf { verified },
            restoredDraft = restoredDraft,
            confirmingReset = exit.confirmingReset,
            discardingDraft = discardingDraft,
            exitId = exit.id,
            answerExit = exit.answer,
            requestExit = exit.request,
        )
    }

    private val canReset get() = editing && session.available && form.readyToSave

    private val restoredDraft: EditorState.RestoredDraft?
        get() {
            if (!hasVerifiedSource) return null
            return recovery?.draft?.notice(if (canReset) ::requestReset else null)
        }

    private fun requestReset() = synchronized(lock) {
        val draft = recovery?.draft ?: return@synchronized
        if (!canReset || draft.timestamp == null || state.value.review?.dialog != null) return@synchronized
        exit.requestReset {
            // A source update may have invalidated the editor while the question was open.
            if (canReset && draft.timestamp != null) resetDraft(draft)
        }
    }

    private fun resetDraft(draft: EditorDraft) {
        discardingDraft = true
        scope.screenScope.launch(Dispatchers.Main.immediate) {
            withContext(NonCancellable) {
                val cleared = draft.clear()
                synchronized(lock) {
                    if (cleared) {
                        draft.dismissNotice()
                        workflow.reset()
                        feedback.clear()
                        session.resetToLatest()
                    }
                    discardingDraft = false
                    publish()
                }
            }
        }
    }

    private fun validationDialog(
        status: EditorSessionStatus,
        active: Boolean,
    ): EditorState.ValidationDialog? {
        val enabled = status.canSubmit || canCopy
        if (!active || !enabled || !status.validation.hasErrors) validationId = null
        val id = validationId ?: return null
        return EditorState.ValidationDialog(id, status.validation.errors) {
            synchronized(lock) {
                if (validationId == id) {
                    validationId = null
                    publish()
                }
            }
        }
    }

    private fun reviewAction(
        token: String,
        action: ReviewAction,
    ) {
        synchronized(lock) {
            if (!canInteract || session.phase != EditorPhase.Editing) return
            // A keystroke may have reached the handle before its change flow or either renderer.
            val input = form.capture()
            workflow.handle(token, action, input)
            publish()
            if (action == ReviewAction.Open && state.value.review?.dialog == null) {
                scope.editorMessage(Res.string.editor_target_changed)
            }
        }
    }

    fun submit(
        lease: () -> (() -> Unit),
        write: suspend (D, V?) -> List<String>,
        onSaved: (List<String>) -> Unit,
    ) = submit(
        lease = lease,
        capture = { Unit },
        write = { input, version, _ -> write(input, version) },
        onSaved = { ids, _ -> onSaved(ids) },
    )

    private fun <P : Any> prepareSave(
        copy: DeletedItem?,
        capture: () -> P?,
        validatePage: (P) -> Boolean,
    ): Pair<VersionedInput<D, V?>, P>? {
        val review = state.value.review
        val page = when {
            session.phase != EditorPhase.Editing -> null

            !editing || copy !== deleted -> {
                scope.editorMessage(Res.string.editor_target_changed)
                null
            }

            review != null -> {
                reviewAction(review.token, ReviewAction.Open)
                null
            }

            else -> feedback.capture(capture, validatePage)
        } ?: return null
        val snapshot = if (copy == null) {
            session.beginSave()
        } else {
            session.beginCopy()?.let { VersionedInput<D, V?>(it, null) }
        }
        if (snapshot == null) {
            validationId = "$owner:validation:${++validationSequence}"
        } else {
            feedback.clear()
            generation++
            observation?.cancel()
        }
        publish()
        if (snapshot == null && validationId == null) scope.editorMessage(Res.string.editor_not_ready)
        return snapshot?.let { it to page }
    }

    /** Sample page-local controls under the same lock as the edit version and the save gate. */
    fun <P : Any> submit(
        lease: () -> (() -> Unit),
        capture: () -> P?,
        write: suspend (D, V?, P) -> List<String>,
        onSaved: (List<String>, P) -> Unit,
        copy: DeletedItem? = null,
        validatePage: (P) -> Boolean = { true },
    ) {
        val (candidate, page) = synchronized(lock) { prepareSave(copy, capture, validatePage) } ?: return
        val release = lease()
        scope.appScope.launch {
            try {
                val result = runCatchingUnlessCancelled {
                    write(candidate.input, candidate.version, page).also { check(it.isNotEmpty()) }
                }
                withContext(Dispatchers.Main.immediate) {
                    val error = result.exceptionOrNull()
                    if (error == null) {
                        synchronized(lock) {
                            session.saved()
                            publish()
                        }
                        onSaved(result.getOrThrow(), page)
                        return@withContext
                    }
                    synchronized(lock) {
                        if (session.phase == EditorPhase.Saving) {
                            if (source == null) {
                                session.failed()
                            } else {
                                feedback.staleWrite = error is StaleEditException
                                session.failed(fresh = null)
                                retry()
                            }
                            publish()
                        }
                    }
                    if (error !is StaleEditException) scope.message(error)
                }
            } finally {
                release()
            }
        }
    }
}
