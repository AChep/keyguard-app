package com.artemchep.keyguard.feature.agent.help

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.agent_auto_setup_overrides_note
import com.artemchep.keyguard.res.agent_auto_setup_overrides_title
import com.artemchep.keyguard.ui.wizard.WizardWarning
import com.artemchep.keyguard.ui.wizard.wizardStartAlignment
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AgentWizardOverrides(overrides: ImmutableList<AgentSetupOverride>) {
    WizardWarning(
        message = stringResource(Res.string.agent_auto_setup_overrides_title),
        detail = stringResource(Res.string.agent_auto_setup_overrides_note),
    ) {
        Column(
            modifier = Modifier.padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            overrides.forEach { override ->
                Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                    Text(
                        override.setting,
                        textAlign = wizardStartAlignment(),
                        style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr),
                    )
                    Text(
                        "${override.path}:${override.line}",
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
                        fontFamily = FontFamily.Monospace,
                        textAlign = wizardStartAlignment(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
