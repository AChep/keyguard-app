package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.copy.formatPercentage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStagePhase
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.icons.ShapedIconSize
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.LocalCompactWizard
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardScaffold
import com.artemchep.keyguard.ui.wizard.wizardHeadingStyle
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun <T : Any> ShareStatusPage(
    title: StringResource?,
    step: T,
    bottomBar: @Composable () -> Unit,
    onBack: (() -> Unit)? = null,
    compactToolbar: Boolean = LocalCompactWizard.current,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    WizardScaffold(
        listVerticalArrangement = Arrangement.Center,
        compactToolbar = compactToolbar,
        title = title?.let { stringResource(it) },
        step = step,
        navigationIcon = { WizardBackButton(onBack) },
        bottomBar = bottomBar,
        content = content,
    )
}

@Composable
internal fun ShareOutcomeStatus(
    title: StringResource,
    outcome: ShareOutcome,
    detail: String? = null,
    content: @Composable () -> Unit = {},
) = ShareStatus(title, detail, icon = { ShareOutcomeIcon(outcome, it) }, content = content)

@Composable
internal fun ShareStatus(
    title: StringResource,
    detail: String? = null,
    icon: @Composable (Dp) -> Unit = { size ->
        KeyguardLoadingIndicator(modifier = Modifier.size(size), contained = true)
    },
    content: @Composable () -> Unit = {},
) {
    val compact = LocalCompactWizard.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val heading = @Composable {
            Text(
                text = stringResource(title),
                style = wizardHeadingStyle(compact).copy(textDirection = TextDirection.Content),
                textAlign = if (compact) TextAlign.Start else TextAlign.Center,
                modifier = Modifier.semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        if (compact) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                icon(40.dp)
                heading()
            }
        } else {
            icon(ShapedIconSize)
            heading()
        }
        if (detail != null) {
            Text(
                detail,
                style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        content()
    }
}

/** Only the sender waits for a receipt. A full progress bar is not proof of delivery. */
@Composable
internal fun ShareTransfer(
    progress: Int,
    sending: Boolean,
    note: String? = null,
    seconds: Int = 0,
) {
    val compact = LocalCompactWizard.current
    val waiting = sending && progress >= COMPLETE_PERCENT
    if (!compact) {
        PairingStage(
            phase = PairingStagePhase.TRANSFERRING,
            sending = sending,
            modifier = Modifier.height(112.dp),
        )
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = if (waiting) {
                stringResource(Res.string.web_share_waiting_for_receipt)
            } else {
                val label = if (sending) Res.string.web_share_sending_title else Res.string.item_receive_progress_title
                stringResource(label, formatPercentage(progress))
            },
            modifier = Modifier.semantics {
                heading()
                if (waiting) liveRegion = LiveRegionMode.Polite
            },
            style = wizardHeadingStyle(compact).copy(textDirection = TextDirection.Content),
            textAlign = TextAlign.Center,
        )
        if (waiting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(
                progress = { progress.toFloat() / COMPLETE_PERCENT },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (note != null) {
            Text(
                text = note,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        ShareCountdown(seconds)
    }
}

private const val COMPLETE_PERCENT = 100
