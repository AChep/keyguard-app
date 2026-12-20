package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.ExitDecision
import com.artemchep.keyguard.presentation.editor.ExitGate
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/** One outstanding decision across navigation, native dismissal and explicit Cancel. */
internal class EditorExit(
    private val scope: RememberStateFlowScope,
    private val decision: () -> ExitDecision,
    private val lock: SynchronizedObject = SynchronizedObject(),
    private val draft: EditorDraft? = null,
    private val changed: (Long?) -> Unit,
) {
    private val owner = Uuid.random()
    private val gate = ExitGate()
    private var navigationQuestion: Long? = null
    private var resetQuestion: Long? = null
    private var hostedQuestion: Long? = null
    private var discarding = false

    val pending get() = gate.question != null
    val confirmingReset get() = pending && gate.question == resetQuestion
    val id get() = gate.question?.let { "$owner:$it" }
    val answer: ((Boolean) -> Unit)?
        get() = gate.question?.takeUnless { it == hostedQuestion }?.let { id -> { discard -> answer(id, discard) } }

    val request: (() -> Unit) -> Unit = { proceed ->
        synchronized(lock) {
            if (!pending) {
                gate.request(decision(), proceed)
                changed(gate.question)
            }
        }
    }

    /** Share the same confirmation gate, but leave the editor and its lease open. */
    fun requestReset(proceed: () -> Unit) = synchronized(lock) {
        if (pending) return@synchronized
        gate.request(ExitDecision.Confirm, proceed)
        resetQuestion = gate.question
        changed(gate.question)
    }

    init {
        scope.interceptExit { reply ->
            synchronized(lock) {
                if (pending) {
                    reply(false)
                    return@synchronized
                }
                val result = decision()
                // Navigation can remove several entries. Retire only after all guards approve.
                if (result == ExitDecision.Confirm && draft != null) reply.onCommit(draft::retire)
                gate.checkExit(result, reply)
                gate.question?.let { question ->
                    navigationQuestion = question
                    if (reply.present { answer(question, it) }) hostedQuestion = question
                }
                changed(gate.question)
            }
        }
    }

    private fun answer(
        question: Long,
        discard: Boolean,
    ) = synchronized(lock) {
        if (gate.question != question || discarding) return@synchronized
        val directDismissal = !confirmingReset && question != navigationQuestion
        if (discard && directDismissal && draft != null) {
            // A direct dismissal owns its draft and must finish deleting it before closing.
            discarding = true
            scope.screenScope.launch(Dispatchers.Main.immediate) {
                val cleared = draft.discard()
                synchronized(lock) {
                    discarding = false
                    gate.answer(question, cleared)
                    changed(gate.question)
                }
            }
        } else {
            gate.answer(question, discard)
            changed(gate.question)
        }
    }
}
