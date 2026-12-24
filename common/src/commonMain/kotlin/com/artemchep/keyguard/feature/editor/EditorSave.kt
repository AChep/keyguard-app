package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.DeletedItem
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorSessionStatus
import com.artemchep.keyguard.presentation.editor.VersionedInput
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

/** Missing access is represented by a null read. Only a verified deletion can authorize a copy. */
internal class EditorRead<D, V> private constructor(
    val current: VersionedInput<D, V>?,
    val deleted: DeletedItem?,
) {
    constructor(current: VersionedInput<D, V>) : this(current, null)
    constructor(deleted: DeletedItem) : this(null, deleted)
}

/** A stale route or a draft restored after access was revoked cannot establish permission. */
internal class DeletedItemCopyGuard {
    private var verified = false
    var offer: DeletedItem? = null
        private set

    fun observe(read: EditorRead<*, *>?) {
        val next = read?.deleted?.takeIf { verified }
        if (offer != next) offer = next
        verified = read?.current != null || offer != null
    }
}

internal fun RememberStateFlowScope.editorMessage(resource: StringResource) {
    screenScope.launch { message(ToastMessage(title = translate(resource))) }
}

/** Both renderers, including keyboard shortcuts, use this exact action. */
internal fun RememberStateFlowScope.saveAction(
    status: EditorState,
    ready: Boolean,
    confirmation: ConfirmationRouteFactory,
    explanation: StringResource,
    submit: () -> Unit,
): (() -> Unit)? = when {
    status.review != null -> status.review.open

    !ready || !status.canSubmit -> null

    status.deleted == null -> submit

    else -> onClick {
        navigate(
            createConfirmationDialogIntent(
                confirmationRouteFactory = confirmation,
                title = translate(Res.string.editor_save_as_new),
                message = translate(explanation),
                onSuccess = submit,
            ),
        )
    }
}

/** Every rejected write gets immediate feedback, even when the inline notice is off screen. */
internal class EditorSaveFeedback(private val scope: RememberStateFlowScope) {
    var staleWrite = false
    var current: EditorState.SaveFeedback? = null
        private set

    /** A rejected page validator supplies its own specific error (for example, an icon conflict). */
    fun <P : Any> capture(
        read: () -> P?,
        validate: (P) -> Boolean,
    ): P? {
        val page = read()
        if (page == null) scope.editorMessage(Res.string.editor_not_ready)
        return page?.takeIf(validate)
    }

    fun clear() {
        current = null
        staleWrite = false
    }

    fun refresh(
        status: EditorSessionStatus,
        failed: Boolean,
        deleted: DeletedItem?,
        available: Boolean,
    ) {
        val outcome = when {
            failed || !available || status.incoming.isNotEmpty() -> null
            status.dirty -> EditorState.SaveFeedback.SaveAgain
            else -> EditorState.SaveFeedback.AlreadyCurrent
        }
        if (staleWrite) {
            val message = when {
                failed -> Res.string.editor_read_error
                deleted != null -> Res.string.editor_deleted
                !available -> Res.string.editor_unavailable
                status.incoming.isNotEmpty() -> Res.string.editor_changed
                status.dirty -> Res.string.editor_save_interrupted
                else -> Res.string.editor_already_current
            }
            scope.editorMessage(message)
            current = outcome
            staleWrite = false
        } else if (current != outcome) {
            current = null
        }
    }
}
