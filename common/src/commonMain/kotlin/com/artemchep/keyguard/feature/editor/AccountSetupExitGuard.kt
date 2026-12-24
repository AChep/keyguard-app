package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.ExitDecision
import kotlinx.coroutines.flow.MutableStateFlow

/** Account setup is a submission. Its draft outlives a picker, SSO or second-factor step. */
internal class AccountSetupExitGuard(
    scope: RememberStateFlowScope,
    private val changed: () -> Boolean,
) {
    private val complete = MutableStateFlow(false)
    val question = MutableStateFlow<Long?>(null)
    private val exit = EditorExit(scope, ::decision) { question.value = it }

    private fun decision() = if (dirty()) ExitDecision.Confirm else ExitDecision.Allow

    private fun dirty() = !complete.value && changed()

    fun authenticated() {
        complete.value = true
    }

    fun state() = EditorState(
        dirty = dirty(),
        exitId = exit.id,
        requestExit = exit.request,
        answerExit = exit.answer,
    )
}
