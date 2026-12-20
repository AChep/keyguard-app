package com.artemchep.keyguard.presentation.editor

class RestoredEdits(
    val groups: Set<String>,
    val unverified: Set<String>,
) {
    /** A restored screen may contain stale, untouched controls from an older page. */
    internal fun <D> apply(
        form: EditorForm<D>,
        latest: D,
        fields: List<EditGroup<D>>,
        original: D,
        preserve: Set<String>,
    ): Set<String> {
        val local = form.capture()
        var draft = latest
        val review = mutableSetOf<String>()
        for (field in fields.filter { it.id in groups || it.id in preserve }) {
            draft = field.replace(draft, local)
            val concurrent = field.id in preserve && !field.same(original, latest)
            if ((field.id in unverified || concurrent) && !field.same(local, latest)) review += field.id
        }
        if (draft != local) form.applyChanges(local, draft)
        return review
    }
}

class VersionedInput<D, V>(
    val input: D,
    val version: V,
)

interface EditorForm<D> {
    fun capture(): D
    fun applyChanges(
        before: D,
        after: D,
    )

    /** Operational prerequisites, such as a loaded page or an eligible destination. */
    val readyToSave: Boolean get() = true

    /** A group can contain several controls that have to be accepted together. */
    fun changes(
        id: String,
        before: D,
        after: D,
    ): List<EditorChange> = listOf(EditorChange(id))
}

/**
 * Identifies a field or list in the form without exposing its value. [rowKey] follows
 * a control within the draft, [elementId] names a stored element when one is known.
 * Only the latter can identify the same element in another revision.
 */
data class EditorChange(
    val id: String,
    val kind: Kind = Kind.Edited,
    val rowKey: String? = null,
    val member: String? = null,
    val elementId: String? = null,
) {
    enum class Kind { Edited, Added, Removed, Reordered }
}

class EditorSessionStatus(
    val dirty: Boolean,
    val canSave: Boolean,
    val canSubmit: Boolean,
    val validation: ValidationResult,
    val changes: List<EditorChange>,
    val incoming: Map<String, List<EditorChange>>,
    val editedGroups: Set<String>,
)

class EditGroup<D>(
    val id: String,
    val same: (D, D) -> Boolean,
    val take: (D, D) -> D,
    /** Return a draft containing both changes, or null to leave the group for review. */
    val reconcile: ((base: D, draft: D, incoming: D) -> D?)? = null,
    /** Without a verified ancestor even a partially matching list must be replaced as a whole. */
    val replace: (D, D) -> D = take,
)

fun <D, T> editGroup(
    id: String,
    get: (D) -> T,
    set: D.(T) -> D,
) = EditGroup<D>(id, { a, b -> get(a) == get(b) }, { into, from -> into.set(get(from)) })

enum class ConflictChoice { UseLatest, KeepMine }
enum class ExitDecision { Allow, Confirm, Wait }
enum class EditorPhase { Editing, Saving, Saved }

/** Confined to the editor dispatcher. Groups must cover the entire input without overlap. */
class EditorSession<D : Any, V>(
    private val form: EditorForm<D>,
    initial: VersionedInput<D, V>,
    private val groups: List<EditGroup<D>>,
    private val validate: (D) -> ValidationResult,
    private val policy: ValidationPolicy = ValidationPolicy.DisableSave,
    // Some drafts depend on several originals. Review a change to that read-only
    // group before applying any of the values derived from it.
    reviewBeforeRebase: String? = null,
) {
    private val prerequisite = reviewBeforeRebase?.let { id -> groups.single { it.id == id } }
    private var base = initial.input
    private var latest = initial
    private val unverified = mutableSetOf<String>()
    val version get() = latest.version
    val incoming get() = latest.input
    private val needsReview get() = unverified.isNotEmpty() || base != latest.input
    var available = true
        private set
    var phase = EditorPhase.Editing
        private set
    var review = 0L
        private set

    init {
        require(groups.distinctBy { it.id }.size == groups.size)
    }

    val dirty get() = phase != EditorPhase.Saved && form.capture() != base
    private val pending get() = prerequisite?.takeUnless { it.same(base, latest.input) }

    val conflicts get() = pending?.let { listOf(it.id) }
        ?: groups.filter { it.id in unverified || !it.same(base, latest.input) }.map { it.id }

    /** Read the controls once so the reported changes and the save gate agree. */
    val status: EditorSessionStatus
        get() = status(form.capture())

    fun status(input: D): EditorSessionStatus {
        val edited = phase != EditorPhase.Saved && input != base
        val changed = if (edited) groups.filterNot { it.same(base, input) } else emptyList()
        val validation = validate(input)
        val ready = readyForSubmission
        return EditorSessionStatus(
            dirty = phase == EditorPhase.Editing && (edited || needsReview),
            canSave = ready && !validation.hasErrors,
            canSubmit = ready && (!validation.hasErrors || policy == ValidationPolicy.ShowErrorsOnSubmit),
            validation = validation,
            changes = changed.flatMap { form.changes(it.id, base, input) },
            editedGroups = changed.mapTo(mutableSetOf()) { it.id } + unverified,
            incoming = conflicts.associateWith {
                if (it in unverified) listOf(EditorChange(it)) else form.changes(it, base, latest.input)
            },
        )
    }

    fun exit(): ExitDecision = when (phase) {
        EditorPhase.Saving -> ExitDecision.Wait

        EditorPhase.Saved -> ExitDecision.Allow

        EditorPhase.Editing -> {
            reconcileLocal(form.capture())
            if (dirty || needsReview) ExitDecision.Confirm else ExitDecision.Allow
        }
    }

    private val canReconcileLocally get() = phase == EditorPhase.Editing && available && pending == null

    /**
     * Equality with the saved value needs no control write. During composition a
     * transient return to the old text must not replace the text under the cursor.
     * A submit, however, commits that revert and can take the saved value.
     */
    fun reconcileLocal(
        input: D,
        committing: Boolean = false,
    ) {
        if (!needsReview || !canReconcileLocally) return
        var accepted = base
        var draft = input
        for (g in groups) {
            if (g.id in unverified || g.reconcile != null || g.same(base, incoming)) continue
            if (g.same(input, incoming)) {
                accepted = g.take(accepted, incoming)
            } else if (committing && g.same(input, base)) {
                draft = g.take(draft, incoming)
                accepted = g.take(accepted, incoming)
            }
        }
        if (base != accepted) {
            base = accepted
            review++
            if (draft != input) form.applyChanges(input, draft)
        }
    }

    // A null read means confirmed absence. Only the first successful read
    // may verify restored deltas, independently of the route's initial values.
    fun observe(
        next: VersionedInput<D, V>?,
        restored: RestoredEdits? = null,
        preserve: Set<String> = emptySet(),
    ) {
        if (phase != EditorPhase.Editing) return
        if (restored != null && next != null) {
            unverified += restored.apply(form, next.input, groups, base, preserve)
            base = next.input
        }
        if (available && next != null && next.input == latest.input) {
            if (needsReview) reconcileLocal(form.capture())
            latest = next
            return
        }
        review++
        available = next != null
        if (next != null) {
            val previous = latest.input.takeIf { pending == null }
            latest = next
            if (pending == null) rebase(previous)
        }
    }

    private fun rebase(previous: D? = null) {
        val next = latest
        val local = form.capture()
        var draft = local
        var accepted = base
        for (g in groups.filterNot { it.id in unverified || it.same(base, next.input) }) {
            draft = when {
                g.same(local, next.input) -> draft
                previous != null && !g.same(previous, base) && g.reconcile == null -> null
                g.same(local, base) -> g.take(draft, next.input)
                else -> g.reconcile?.invoke(base, draft, next.input)
            } ?: continue
            accepted = g.take(accepted, next.input)
        }
        base = accepted
        if (draft != local) form.applyChanges(local, draft)
    }

    /** Drop all local edits, including unreconciled changes to complex sections. */
    fun resetToLatest() {
        check(phase == EditorPhase.Editing)
        val local = form.capture()
        base = incoming
        unverified.clear()
        review++
        if (local != incoming) form.applyChanges(local, incoming)
    }

    /** A review is applied as a single control update, or rejected in its entirety. */
    fun applyChoices(
        seen: Long,
        choices: Map<String, ConflictChoice>,
    ) {
        val current = phase == EditorPhase.Editing && available && seen == review
        if (!current || choices.isEmpty() || choices.keys != conflicts.toSet()) return
        val required = pending
        if (required != null) {
            if (choices[required.id] == ConflictChoice.UseLatest) {
                review++
                rebase()
            }
            return
        }
        val local = form.capture()
        var draft = local
        var accepted = base
        for (g in groups) {
            val choice = choices[g.id] ?: continue
            val take = if (g.id in unverified) g.replace else g.take
            if (choice == ConflictChoice.UseLatest) draft = take(draft, incoming)
            accepted = g.replace(accepted, incoming)
        }
        unverified.clear()
        base = accepted
        review++
        if (local != draft) form.applyChanges(local, draft)
    }

    val canSave get() = candidate != null

    private val readyForSubmission
        get() = phase == EditorPhase.Editing && available && !needsReview && form.readyToSave

    private val candidate: D?
        get() = if (readyForSubmission) form.capture().takeUnless { validate(it).hasErrors } else null

    fun beginSave(): VersionedInput<D, V>? {
        if (needsReview) reconcileLocal(form.capture(), committing = true)
        val input = candidate ?: return null
        phase = EditorPhase.Saving
        return VersionedInput(input, latest.version)
    }

    fun saved() {
        check(phase == EditorPhase.Saving)
        phase = EditorPhase.Saved
    }

    /** Only an explicitly authorized copy can use a draft whose original is gone. */
    fun beginCopy(): D? {
        if (phase != EditorPhase.Editing || available || !form.readyToSave) return null
        return form.capture().takeUnless { validate(it).hasErrors }?.also { phase = EditorPhase.Saving }
    }

    /** Pass null when the source needs to be checked again before another save. */
    fun failed(fresh: VersionedInput<D, V>? = latest) {
        check(phase == EditorPhase.Saving)
        phase = EditorPhase.Editing
        observe(fresh)
    }
}

class ExitGate {
    private var reply: ((Boolean) -> Unit)? = null
    private var sequence = 0L
    var question: Long? = null
        private set

    fun request(
        decision: ExitDecision,
        proceed: () -> Unit,
    ) = checkExit(decision) { approved -> if (approved) proceed() }

    fun checkExit(
        decision: ExitDecision,
        answer: (Boolean) -> Unit,
    ) {
        when {
            question != null || decision == ExitDecision.Wait -> answer(false)

            decision == ExitDecision.Allow -> answer(true)

            else -> {
                reply = answer
                question = ++sequence
            }
        }
    }

    fun answer(
        id: Long,
        discard: Boolean,
    ) {
        if (question != id) return
        val action = reply
        reply = null
        question = null
        action?.invoke(discard)
    }
}
