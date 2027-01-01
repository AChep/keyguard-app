package com.artemchep.keyguard.feature.navigation

import androidx.compose.runtime.mutableStateOf

/** Each guard votes once. Only a validated removal may consume its drafts. */
fun interface ExitReply : (Boolean) -> Unit {
    fun onCommit(action: (done: () -> Unit) -> Unit) = Unit
    fun present(answer: (Boolean) -> Unit): Boolean = false
}

typealias ExitGuard = (ExitReply) -> Unit

/** The editor may be covered by another screen or belong to a background tab. */
internal class ExitPrompt {
    private val pending = mutableStateOf<((Boolean) -> Unit)?>(null)
    val question get() = pending.value

    private var cleanups = 0
    private var pendingClose: (() -> Unit)? = null

    // Ordinary navigation may finish immediately. Quitting the process must wait
    // for all committed discards, including one from a recently popped screen.
    fun commit(action: (done: () -> Unit) -> Unit) {
        cleanups++
        action {
            cleanups--
            if (cleanups == 0) {
                val close = pendingClose
                pendingClose = null
                close?.invoke()
            }
        }
    }

    fun afterCleanup(close: () -> Unit) {
        if (cleanups == 0) close() else pendingClose = close
    }

    fun dispose() {
        pendingClose = null
        question?.invoke(false)
    }

    fun show(answer: (Boolean) -> Unit): ((Boolean) -> Unit)? {
        if (pending.value != null) {
            answer(false)
            return null
        }
        val question = object : (Boolean) -> Unit {
            override fun invoke(allowed: Boolean) {
                if (pending.value !== this) return
                pending.value = null
                answer(allowed)
            }
        }
        pending.value = question
        return question
    }
}

internal fun List<ExitGuard>.requestExit(
    prompt: ExitPrompt? = null,
    valid: () -> Boolean = { true },
    proceed: () -> Unit,
) {
    val approved = mutableListOf<(() -> Unit) -> Unit>()
    fun ask(index: Int) {
        if (!valid()) return
        val guard = getOrNull(index)
        if (guard == null) {
            approved.forEach { action ->
                if (prompt != null) prompt.commit(action) else action {}
            }
            proceed()
            return
        }
        guard(object : ExitReply {
            private var answered = false
            private var hosted: ((Boolean) -> Unit)? = null

            override fun onCommit(action: (done: () -> Unit) -> Unit) {
                if (!answered) approved += action
            }

            override fun present(answer: (Boolean) -> Unit): Boolean {
                if (prompt == null) return false
                hosted = prompt.show(answer)
                return true
            }

            override fun invoke(allowed: Boolean) {
                if (answered) return
                answered = true
                // The guard can withdraw its vote when its editor expires. The question
                // ignores this if already answered or replaced by another guard's.
                hosted?.invoke(false)
                if (allowed) ask(index + 1)
            }
        })
    }
    ask(0)
}
