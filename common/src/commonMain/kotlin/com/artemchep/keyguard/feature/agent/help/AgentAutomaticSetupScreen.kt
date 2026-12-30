package com.artemchep.keyguard.feature.agent.help

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.additem_key_generator_back_title
import com.artemchep.keyguard.res.agent_auto_setup_apply_action
import com.artemchep.keyguard.res.agent_auto_setup_applying_status
import com.artemchep.keyguard.res.agent_auto_setup_check_action
import com.artemchep.keyguard.res.agent_auto_setup_check_retry_action
import com.artemchep.keyguard.res.agent_auto_setup_discard_action
import com.artemchep.keyguard.res.agent_auto_setup_discard_message
import com.artemchep.keyguard.res.agent_auto_setup_discard_title
import com.artemchep.keyguard.res.agent_auto_setup_refresh_action
import com.artemchep.keyguard.res.agent_auto_setup_remove_action
import com.artemchep.keyguard.res.agent_auto_setup_remove_record_action
import com.artemchep.keyguard.res.agent_auto_setup_review_retry_action
import com.artemchep.keyguard.res.agent_auto_setup_reviewing_status
import com.artemchep.keyguard.res.agent_auto_setup_step_check_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_check_title
import com.artemchep.keyguard.res.agent_auto_setup_step_finish_title
import com.artemchep.keyguard.res.agent_auto_setup_step_review_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_review_no_changes_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_review_title
import com.artemchep.keyguard.res.agent_auto_setup_step_run_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_run_title
import com.artemchep.keyguard.res.agent_auto_setup_step_settings_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_settings_title
import com.artemchep.keyguard.res.agent_auto_setup_step_terminals_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_undo_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_undo_record_detail
import com.artemchep.keyguard.res.agent_auto_setup_step_undo_title
import com.artemchep.keyguard.res.agent_auto_setup_termux_run_note
import com.artemchep.keyguard.res.agent_auto_setup_wizard_title
import com.artemchep.keyguard.res.agent_auto_setup_wizard_undo_title
import com.artemchep.keyguard.res.continue_
import com.artemchep.keyguard.res.done
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.ui.wizard.LocalCompactWizard
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardBottomBar
import com.artemchep.keyguard.ui.wizard.WizardDiscardDialog
import com.artemchep.keyguard.ui.wizard.WizardSecondaryButton
import com.artemchep.keyguard.ui.wizard.WizardStepHeader
import com.artemchep.keyguard.ui.wizard.WizardStepScaffold
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AgentAutomaticSetupScreen(
    agent: SetupAgent,
    mode: AgentSetupMode,
    includeSshBookmarks: Boolean,
) {
    AgentAutomaticSetupContent(agent, mode, produceAgentAutomaticSetupState(agent, mode, includeSshBookmarks))
}

@Composable
internal fun AgentAutomaticSetupContent(
    agent: SetupAgent,
    mode: AgentSetupMode,
    state: AgentAutomaticSetupState?,
) {
    val title = if (mode == AgentSetupMode.UNDO) {
        Res.string.agent_auto_setup_wizard_undo_title
    } else {
        Res.string.agent_auto_setup_wizard_title
    }
    WizardStepScaffold(
        title = stringResource(title, stringResource(agent.protocol)),
        step = state?.data?.step,
        header = { page -> state?.let { agentWizardHeader(it.data.copy(step = page)) } },
        navigationIcon = {
            WizardBackButton(
                onBack = state?.onBack,
                enabled = state?.data?.mutating == false,
            )
        },
        bottomBar = { state?.let { AgentWizardBottomBar(it) } },
    ) { page ->
        requireNotNull(state)
        AgentWizardPage(state, page)
    }
    if (state?.data?.confirmingDiscard == true) {
        WizardDiscardDialog(
            title = stringResource(Res.string.agent_auto_setup_discard_title),
            text = stringResource(Res.string.agent_auto_setup_discard_message),
            action = stringResource(Res.string.agent_auto_setup_discard_action),
            onDiscard = state.onDiscard,
            onDismiss = state.onDismissDiscard,
        )
    }
}

private val AgentSetupData.blocked: Boolean
    get() = !available || !setupAllowed && step != AgentSetupStep.RESULT

@Composable
private fun AgentWizardBottomBar(state: AgentAutomaticSetupState) {
    val data = state.data
    if (data.blocked) {
        WizardBottomBar(
            text = stringResource(Res.string.additem_key_generator_back_title),
            onClick = state.onBack,
            tonal = true,
        )
        return
    }
    if (data.step == AgentSetupStep.RESULT && state.onRetry != null) {
        WizardBottomBar(
            text = stringResource(
                if (LocalCompactWizard.current) Res.string.retry else Res.string.agent_auto_setup_check_retry_action,
            ),
            onClick = state.onRetry,
            secondaryAction = { modifier ->
                WizardSecondaryButton(
                    stringResource(Res.string.done),
                    state.onContinue ?: state.onBack,
                    modifier,
                )
            },
        )
        return
    }
    val reviewing = data.reviewStatus?.recovery == true || data.operation == AgentSetupOperation.REVIEWING
    WizardBottomBar(
        text = stringResource(agentWizardAction(data)),
        onClick = state.onPrimaryAction,
        loading = data.busy && data.step != AgentSetupStep.RESULT,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        tonal = reviewing,
    )
}

// An undo without file edits still removes the helper's record of this setup.
private val AgentSetupData.removingRecordOnly: Boolean
    get() = mode == AgentSetupMode.UNDO && plan?.edits?.isEmpty() == true

internal fun agentWizardAction(data: AgentSetupData): StringResource = when {
    data.step == AgentSetupStep.RESULT -> Res.string.done
    data.operation == AgentSetupOperation.REVIEWING -> Res.string.agent_auto_setup_reviewing_status
    data.operation == AgentSetupOperation.APPLYING -> Res.string.agent_auto_setup_applying_status
    data.step == AgentSetupStep.SETTINGS || data.external -> Res.string.continue_
    data.reviewStatus == AgentSetupReviewStatus.FAILED -> Res.string.agent_auto_setup_review_retry_action
    data.reviewStatus?.recovery == true -> Res.string.agent_auto_setup_refresh_action
    data.removingRecordOnly -> Res.string.agent_auto_setup_remove_record_action
    data.mode == AgentSetupMode.UNDO -> Res.string.agent_auto_setup_remove_action
    data.plan?.edits?.isEmpty() == true -> Res.string.agent_auto_setup_check_action
    else -> Res.string.agent_auto_setup_apply_action
}

@Composable
private fun agentWizardHeader(data: AgentSetupData): WizardStepHeader? {
    if (data.blocked) return null
    // The compact toolbar already asks the user to review changes. Keep the
    // first file in reach without pushing the progress indicator off screen.
    val compact = LocalCompactWizard.current
    val detail = agentWizardDescription(data).takeUnless {
        compact && it == Res.string.agent_auto_setup_step_review_detail
    }
    return WizardStepHeader(
        stepNumber = data.stepNumber,
        stepCount = data.stepCount,
        title = stringResource(agentWizardHeading(data)),
        detail = detail?.let { stringResource(it) },
    )
}

internal fun agentWizardHeading(data: AgentSetupData): StringResource = when {
    data.step == AgentSetupStep.SETTINGS -> Res.string.agent_auto_setup_step_settings_title
    data.step == AgentSetupStep.RESULT && data.mode == AgentSetupMode.UNDO ->
        Res.string.agent_auto_setup_step_finish_title
    data.step == AgentSetupStep.RESULT -> Res.string.agent_auto_setup_step_check_title
    data.mode == AgentSetupMode.UNDO -> Res.string.agent_auto_setup_step_undo_title
    data.external -> Res.string.agent_auto_setup_step_run_title
    else -> Res.string.agent_auto_setup_step_review_title
}

internal fun agentWizardDescription(data: AgentSetupData): StringResource? = when (data.step) {
    AgentSetupStep.SETTINGS -> if (data.sshConfig) {
        Res.string.agent_auto_setup_step_settings_detail
    } else {
        Res.string.agent_auto_setup_step_terminals_detail
    }
    AgentSetupStep.RESULT -> if (data.external || data.mode == AgentSetupMode.UNDO) {
        null
    } else {
        Res.string.agent_auto_setup_step_check_detail
    }
    AgentSetupStep.REVIEW -> agentReviewDescription(data)
}

private fun agentReviewDescription(data: AgentSetupData): StringResource? = when {
    data.termux && data.mode == AgentSetupMode.CONFIGURE -> Res.string.agent_auto_setup_termux_run_note
    data.external -> Res.string.agent_auto_setup_step_run_detail
    data.plan == null || data.error != null || data.plan.conflicts.isNotEmpty() -> null
    data.removingRecordOnly -> Res.string.agent_auto_setup_step_undo_record_detail
    data.mode == AgentSetupMode.UNDO -> Res.string.agent_auto_setup_step_undo_detail
    data.reviewStatus == AgentSetupReviewStatus.READY && data.plan.edits.isEmpty() ->
        Res.string.agent_auto_setup_step_review_no_changes_detail
    else -> Res.string.agent_auto_setup_step_review_detail
}
