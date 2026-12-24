package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.presentation.editor.EditGroup
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorSession
import com.artemchep.keyguard.presentation.editor.EditorSessionStatus
import com.artemchep.keyguard.res.*

/** Only fields opted in by their feature receive a textual comparison. */
internal suspend fun <D> TranslatorScope.reviewPreviews(
    text: Map<String, (D) -> String>,
    flags: Map<String, (D) -> Boolean>,
): (String, D) -> String? {
    val empty = translate(Res.string.editor_review_empty)
    val yes = translate(Res.string.yes)
    val no = translate(Res.string.no)
    return { id, input ->
        text[id]?.invoke(input)?.ifEmpty { empty }
            ?: flags[id]?.invoke(input)?.let { if (it) yes else no }
    }
}

internal class EditorReviewConfig<D>(
    val labels: Map<String, String>,
    val preview: (String, D) -> String? = { _, _ -> null },
    val explanations: Map<String, String> = emptyMap(),
    val prerequisite: String? = null,
    val allowKeep: (String) -> Boolean = { true },
    val controlIds: Map<String, String> = emptyMap(),
) {
    fun canKeep(id: String) = id != prerequisite && allowKeep(id)
}

class EditorReview(
    val token: String,
    val fieldIds: Set<String>,
    val incoming: List<EditorChange>,
    val open: () -> Unit,
    val dialog: Dialog?,
    controlIds: Map<String, String> = emptyMap(),
) {
    /** Concrete controls can have different IDs from the groups resolved in the dialog. */
    val rowIds = buildSet {
        fieldIds.forEach { add(controlIds[it] ?: it) }
        for (change in incoming) {
            add(controlIds[change.id] ?: change.id)
            change.rowKey?.let(::add)
            change.elementId?.let { add(storedRowKey(change.id, it)) }
        }
    }

    class Dialog(
        val id: String,
        val items: List<Item>,
        val choose: (String, ConflictChoice) -> Unit,
        val cancel: () -> Unit,
        val applyToken: String?,
        val apply: (() -> Unit)?,
    )

    // Only explicit, displayable previews may cross the renderer boundary.
    class Item(
        val id: String,
        val label: String,
        val mine: String?,
        val saved: String?,
        val canKeep: Boolean,
        val selected: ConflictChoice?,
        val changed: Boolean,
        val explanation: String?,
    )
}

internal sealed interface ReviewAction {
    data object Open : ReviewAction
    data object Cancel : ReviewAction
    class Select(
        val id: String,
        val choice: ConflictChoice,
    ) : ReviewAction
    class Apply(val token: String) : ReviewAction
}

/** Owned by the editor lock. Choices are temporary and never enter draft storage. */
internal class ReviewWorkflow<D : Any, V>(
    private val owner: String,
    private val session: EditorSession<D, V>,
    groups: List<EditGroup<D>>,
    private val config: EditorReviewConfig<D>,
    private val dispatch: (String, ReviewAction) -> Unit,
) {
    init {
        require(groups.all { it.id in config.labels }) { "Every editor group needs a review label" }
    }

    private val fields = groups.associateBy { it.id }
    private val choices = mutableMapOf<String, ConflictChoice>()
    private val changed = mutableSetOf<String>()
    private var input: D? = null
    private var saved: D? = null
    private var version: V? = null
    private var seen = -1L
    private var allowed = emptyMap<String, Boolean>()
    private var sequence = 0L
    private var dialogId: String? = null
    private val token get() = "$owner:review:$sequence"
    private var selection = 0L
    private val applyToken get() = "$token:$selection"

    fun reset() {
        input = null
        saved = null
        version = null
        dialogId = null
        allowed = emptyMap()
        choices.clear()
        changed.clear()
        sequence++
    }

    fun render(
        local: D,
        status: EditorSessionStatus,
        active: Boolean,
    ): EditorReview? {
        if (!active || status.incoming.isEmpty()) {
            if (input != null) reset()
            return null
        }
        val actions = status.incoming.keys.associateWith(config::canKeep)
        val invalidated = actions.keys.filter { id ->
            val field = fields.getValue(id)
            allowed[id] != actions[id] || input?.let { field.same(it, local) } != true ||
                saved?.let { field.same(it, session.incoming) } != true
        }
        val updated = seen != session.review || version != session.version
        if (updated || invalidated.isNotEmpty() || allowed != actions) {
            sequence++
            if (dialogId != null) {
                changed.retainAll(actions.keys)
                changed.addAll(invalidated)
                choices.keys.retainAll(actions.keys)
                invalidated.forEach(choices::remove)
            }
        }
        allowed = actions
        input = local
        saved = session.incoming
        version = session.version
        seen = session.review
        val stamp = token
        return EditorReview(
            token = stamp,
            fieldIds = actions.keys,
            controlIds = config.controlIds,
            incoming = status.incoming.values.flatten(),
            open = { dispatch(stamp, ReviewAction.Open) },
            dialog = dialogId?.let { dialog(it, stamp, local) },
        )
    }

    private fun dialog(
        id: String,
        stamp: String,
        local: D,
    ): EditorReview.Dialog {
        val confirmation = applyToken.takeIf { choices.keys == allowed.keys }
        return EditorReview.Dialog(
            id = id,
            items = allowed.map { (key, keep) ->
                EditorReview.Item(
                    id = key,
                    label = config.labels.getValue(key),
                    mine = config.preview(key, local),
                    saved = config.preview(key, session.incoming),
                    canKeep = keep,
                    selected = choices[key],
                    changed = key in changed,
                    explanation = config.explanations[key],
                )
            },
            choose = { key, choice -> dispatch(stamp, ReviewAction.Select(key, choice)) },
            cancel = { dispatch(id, ReviewAction.Cancel) },
            applyToken = confirmation,
            apply = confirmation?.let { { dispatch(stamp, ReviewAction.Apply(it)) } },
        )
    }

    fun handle(
        stamp: String,
        action: ReviewAction,
        local: D,
    ) {
        if (action == ReviewAction.Cancel && stamp == dialogId) {
            reset()
            return
        }
        if (!isCurrent(stamp, local)) return
        when {
            action == ReviewAction.Open && dialogId == null -> {
                session.reconcileLocal(local, committing = true)
                if (session.conflicts.isNotEmpty()) dialogId = "$owner:dialog:${++sequence}"
            }

            dialogId == null -> Unit

            action is ReviewAction.Select -> select(action)

            action is ReviewAction.Apply && action.token == applyToken && choices.keys == allowed.keys -> {
                session.applyChoices(seen, choices)
                reset()
            }
        }
    }

    private fun isCurrent(
        stamp: String,
        local: D,
    ): Boolean {
        val reviewed = input ?: return false
        val current = stamp == token && seen == session.review && version == session.version
        return current && allowed.all { (id, keep) ->
            fields.getValue(id).same(reviewed, local) && keep == config.canKeep(id)
        }
    }

    private fun select(action: ReviewAction.Select) {
        val keep = allowed[action.id] ?: return
        if (!keep && action.choice == ConflictChoice.KeepMine) return
        choices[action.id] = action.choice
        changed.remove(action.id)
        selection++
    }
}
