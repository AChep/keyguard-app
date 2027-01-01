package com.artemchep.keyguard.feature.agent.help

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.artemchep.keyguard.feature.home.vault.component.CheckboxItem
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.agent_auto_setup_applied
import com.artemchep.keyguard.res.agent_auto_setup_check_failed
import com.artemchep.keyguard.res.agent_auto_setup_check_succeeded
import com.artemchep.keyguard.res.agent_auto_setup_checking_status
import com.artemchep.keyguard.res.agent_auto_setup_conflicts_title
import com.artemchep.keyguard.res.agent_auto_setup_diagnostics_title
import com.artemchep.keyguard.res.agent_auto_setup_error_details_title
import com.artemchep.keyguard.res.agent_auto_setup_external_check_text
import com.artemchep.keyguard.res.agent_auto_setup_external_unverified_note
import com.artemchep.keyguard.res.agent_auto_setup_files_to_change_plural
import com.artemchep.keyguard.res.agent_auto_setup_gpg_note
import com.artemchep.keyguard.res.agent_auto_setup_host_label
import com.artemchep.keyguard.res.agent_auto_setup_hosts_all
import com.artemchep.keyguard.res.agent_auto_setup_hosts_label
import com.artemchep.keyguard.res.agent_auto_setup_hosts_one
import com.artemchep.keyguard.res.agent_auto_setup_no_changes
import com.artemchep.keyguard.res.agent_auto_setup_refresh_action
import com.artemchep.keyguard.res.agent_auto_setup_review_required_note
import com.artemchep.keyguard.res.agent_auto_setup_ssh_note
import com.artemchep.keyguard.res.agent_auto_setup_terminals_label
import com.artemchep.keyguard.res.agent_auto_setup_unavailable
import com.artemchep.keyguard.res.agent_auto_setup_undone
import com.artemchep.keyguard.res.attachment_preview_json_collapsed
import com.artemchep.keyguard.res.attachment_preview_json_expanded
import com.artemchep.keyguard.res.none
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.DropdownIcon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.wizard.WizardChoice
import com.artemchep.keyguard.ui.wizard.WizardError
import com.artemchep.keyguard.ui.wizard.WizardInfo
import com.artemchep.keyguard.ui.wizard.WizardSummaryRow
import com.artemchep.keyguard.ui.wizard.WizardWarning
import com.artemchep.keyguard.ui.wizard.revealWizardMessage
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AgentWizardPage(state: AgentAutomaticSetupState, page: AgentSetupStep) {
    if (!state.data.available) {
        val error = state.data.unavailableError
        if (error != null) {
            AgentWizardError(error)
        } else {
            WizardInfo(stringResource(Res.string.agent_auto_setup_unavailable))
        }
        return
    }
    if (!state.data.setupAllowed && page != AgentSetupStep.RESULT) {
        WizardInfo(agentSetupEnableMessage(state.data.agent))
        return
    }
    when (page) {
        AgentSetupStep.SETTINGS -> AgentWizardSettings(state)
        AgentSetupStep.REVIEW -> if (state.data.external) {
            AgentWizardExternalRun(state.data)
        } else {
            AgentWizardReview(state)
        }
        AgentSetupStep.RESULT -> AgentWizardResult(state.data)
    }
}

@Composable
private fun AgentWizardSettings(state: AgentAutomaticSetupState) {
    val data = state.data
    if (data.sshConfig) {
        Section(text = stringResource(Res.string.agent_auto_setup_hosts_label))
        ItemGroup(Modifier.selectableGroup()) {
            item {
                WizardChoice(
                    title = stringResource(Res.string.agent_auto_setup_hosts_all),
                    icon = Icons.Outlined.Language,
                    selected = !data.oneHost,
                    enabled = data.editable,
                    onClick = { state.onHostScopeChange(false) },
                )
            }
            item {
                WizardChoice(
                    title = stringResource(Res.string.agent_auto_setup_hosts_one),
                    icon = Icons.Outlined.Computer,
                    selected = data.oneHost,
                    enabled = data.editable,
                    onClick = { state.onHostScopeChange(true) },
                )
            }
        }
        if (data.oneHost) {
            FlatTextField(
                modifier = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding),
                label = stringResource(Res.string.agent_auto_setup_host_label),
                value = state.host,
                singleLine = true,
            )
        }
    }
    ItemGroup {
        data.shells.forEach { shell ->
            item(shell) {
                CheckboxItem(
                    boxAtEnd = true,
                    title = { Text(shell.title, style = MaterialTheme.typography.titleMedium) },
                    checked = shell in data.selectedShells,
                    onCheckedChange = { _: Boolean -> state.onShellToggle(shell) }.takeIf { data.editable },
                )
            }
        }
    }
}

@Composable
private fun AgentWizardReview(state: AgentAutomaticSetupState) {
    val data = state.data
    when (data.reviewStatus) {
        AgentSetupReviewStatus.REQUIRED -> WizardInfo(stringResource(Res.string.agent_auto_setup_review_required_note))
        AgentSetupReviewStatus.REVIEWING -> {
            AgentWizardSummary(data)
            return // The action already announces progress.
        }
        else -> Unit
    }
    data.error?.let { AgentWizardError(it) }
    data.plan?.let { AgentWizardPlan(data, it) }
    if (data.reviewStatus == AgentSetupReviewStatus.READY) {
        TextButton(
            modifier = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding),
            onClick = { state.onRefresh?.invoke() },
            enabled = state.onRefresh != null,
        ) { Text(stringResource(Res.string.agent_auto_setup_refresh_action)) }
    }
}

@Composable
private fun AgentWizardPlan(data: AgentSetupData, plan: AgentSetupPlan) {
    if (plan.conflicts.isNotEmpty()) {
        val messages = plan.conflicts.map { agentSetupConflictText(it) }.joinToString("\n\n")
        WizardWarning(
            message = stringResource(Res.string.agent_auto_setup_conflicts_title),
            detail = messages,
            modifier = Modifier.revealWizardMessage(messages),
        )
    }
    if (plan.overrides.isNotEmpty()) AgentWizardOverrides(plan.overrides)
    AgentWizardSummary(data)
    if (plan.edits.isNotEmpty()) {
        AgentSetupBodyLabel(
            pluralStringResource(
                Res.plurals.agent_auto_setup_files_to_change_plural,
                plan.edits.size,
                plan.edits.size,
            ),
        )
        ItemGroup {
            plan.edits.forEach { edit ->
                item { AgentWizardFile(edit) }
            }
        }
    }
    if (!plan.undo) {
        AgentWizardNotes(data.agent)
    }
}

@Composable
private fun AgentWizardSummary(data: AgentSetupData) {
    if (data.mode == AgentSetupMode.UNDO) return
    ItemGroup {
        if (data.sshConfig) {
            item {
                WizardSummaryRow(
                    icon = if (data.oneHost) Icons.Outlined.Computer else Icons.Outlined.Language,
                    title = stringResource(Res.string.agent_auto_setup_hosts_label),
                    value = if (data.oneHost) {
                        data.host.trim()
                    } else {
                        stringResource(Res.string.agent_auto_setup_hosts_all)
                    },
                )
            }
        }
        item {
            WizardSummaryRow(
                icon = Icons.Outlined.Terminal,
                title = stringResource(Res.string.agent_auto_setup_terminals_label),
                value = data.selectedShells.joinToString { it.title }.ifEmpty { stringResource(Res.string.none) },
            )
        }
    }
}

@Composable
private fun AgentWizardNotes(agent: SetupAgent) {
    val color = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha)
    Column(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = Dimens.verticalPadding),
        verticalArrangement = Arrangement.spacedBy(Dimens.verticalPadding),
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, tint = color)
        val note = when (agent) {
            SetupAgent.SSH -> Res.string.agent_auto_setup_ssh_note
            SetupAgent.GPG -> Res.string.agent_auto_setup_gpg_note
        }
        Text(stringResource(note), style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
private fun AgentWizardError(error: AgentSetupError) {
    WizardError(agentSetupErrorText(error))
    error.detail?.let { detail ->
        AgentWizardDetails(title = stringResource(Res.string.agent_auto_setup_error_details_title)) {
            AgentSetupCodeBlock(detail)
        }
    }
}

@Composable
private fun AgentWizardDetails(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    val state = stringResource(
        if (expanded) Res.string.attachment_preview_json_expanded else Res.string.attachment_preview_json_collapsed,
    )
    Column {
        FlatItemLayoutExpressive(
            rowModifier = Modifier.semantics { stateDescription = state },
            leading = { Icon(Icons.Outlined.Description, null) },
            content = {
                Text(title, style = MaterialTheme.typography.titleMedium)
            },
            trailing = { DropdownIcon(expanded = expanded) },
            onClick = { expanded = !expanded },
        )
        ExpandedIfNotEmpty(Unit.takeIf { expanded }) {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.verticalPadding), content = content)
        }
    }
}

@Composable
private fun AgentWizardExternalRun(data: AgentSetupData) {
    if (data.hostCli != null) {
        AgentSetupCodeBlock(hostCliCommand(data, data.hostCli))
        return
    }
    AgentSetupCodeBlock(termuxSetupCommand(data))
}

@Composable
private fun AgentWizardResult(data: AgentSetupData) {
    if (data.external) {
        WizardInfo(stringResource(Res.string.agent_auto_setup_external_unverified_note))
        if (data.mode == AgentSetupMode.CONFIGURE) {
            AgentSetupParagraph(stringResource(Res.string.agent_auto_setup_external_check_text))
            AgentSetupCodeBlock(externalCheckCommand(data.agent, data.hostCli?.endpoint))
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.verticalPadding)) {
        AgentSetupStatusRow(
            status = AgentSetupStatus.OK,
            text = stringResource(when {
                data.mode == AgentSetupMode.UNDO -> Res.string.agent_auto_setup_undone
                data.applied -> Res.string.agent_auto_setup_applied
                else -> Res.string.agent_auto_setup_no_changes
            }),
        )
        if (data.operation == AgentSetupOperation.VERIFYING) {
            AgentSetupStatusRow(AgentSetupStatus.PENDING, stringResource(Res.string.agent_auto_setup_checking_status))
        }
        if (data.verified == true) {
            AgentSetupStatusRow(AgentSetupStatus.OK, stringResource(Res.string.agent_auto_setup_check_succeeded))
        }
        if (data.verified == false) {
            AgentSetupStatusRow(AgentSetupStatus.WARNING, stringResource(Res.string.agent_auto_setup_check_failed))
        }
    }
    (data.error?.detail ?: data.diagnostic)?.let { diagnostic ->
        AgentWizardDetails(title = stringResource(Res.string.agent_auto_setup_diagnostics_title)) {
            AgentSetupCodeBlock(diagnostic)
        }
    }
}
