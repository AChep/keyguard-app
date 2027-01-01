package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingCodeCountdown
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingSasDigits
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStagePhase
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.icons.ShapedIcon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.okContainer
import com.artemchep.keyguard.ui.theme.onOkContainer
import com.artemchep.keyguard.ui.theme.onWarningContainer
import com.artemchep.keyguard.ui.theme.warningContainer
import com.artemchep.keyguard.ui.wizard.LocalCompactWizard
import com.artemchep.keyguard.ui.wizard.WizardHeading
import com.artemchep.keyguard.ui.wizard.WizardLayout
import com.artemchep.keyguard.ui.wizard.WizardNote
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.seconds

// The sharing screens build on the pieces of the wizards, the pairing
// screens and the passkey sign-in: a step is a header, grouped rows and
// notes, with its action at the bottom.

internal const val SHARE_LARGE_TEXT_SCALE = 1.3f

internal class ShareStep(
    val icon: ImageVector,
    val title: String,
    val detail: String,
)

internal class ShareAction(
    val label: StringResource,
    val onClick: () -> Unit,
)

/** Both sides use the same verification heading. The sender always shows the digits in order. */
@Composable
internal fun ShareVerification(
    title: StringResource,
    prompt: String,
    digits: String,
    seconds: Int = 0,
    confirm: (() -> Unit)?,
    cancel: () -> Unit,
) {
    WizardLayout { compact ->
        ShareStatusPage(
            title = if (compact) Res.string.vault_share_verify_step_title else title,
            step = digits,
            bottomBar = {
                if (confirm == null) {
                    ShareActionBar(stringResource(Res.string.cancel), cancel, tonal = true)
                } else {
                    ShareActionBar(
                        text = stringResource(Res.string.vault_share_confirm_button),
                        onClick = confirm,
                        secondary = ShareAction(Res.string.vault_share_cancel_button, cancel),
                    )
                }
            },
        ) {
            ShareVerificationHeader(prompt, confirming = confirm != null)
            Box(
                Modifier.fillMaxWidth().padding(horizontal = Dimens.fieldHorizontalPadding),
                contentAlignment = Alignment.Center,
            ) {
                PairingSasDigits(sas = digits, animate = false)
            }
            if (seconds > 0) ShareCountdown(seconds, Modifier.align(Alignment.CenterHorizontally))
            WizardNote(stringResource(Res.string.vault_share_password_safety_note), textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun ShareVerificationHeader(
    prompt: String,
    confirming: Boolean = false,
) {
    val compact = LocalCompactWizard.current
    if (!compact) {
        PairingStage(
            phase = if (confirming) PairingStagePhase.VERIFY else PairingStagePhase.SHOW_CODE,
            modifier = Modifier.height(112.dp),
        )
    }
    WizardHeading(
        title = if (compact) null else stringResource(Res.string.vault_share_verify_step_title),
        text = prompt,
        centered = true,
    )
}

/** The time left, as the pairing shows the time left of its code. Nothing once it is unknown. */
@Composable
internal fun ShareCountdown(
    seconds: Int,
    modifier: Modifier = Modifier,
) {
    if (seconds <= 0) return
    Box(modifier = modifier) {
        PairingCodeCountdown(
            remaining = seconds.seconds,
            label = Res.string.vault_share_time_remaining,
        )
    }
}

internal enum class ShareOutcome(val icon: ImageVector) {
    NEUTRAL(Icons.Outlined.Info),
    RECEIVED(Icons.Outlined.Check),
    UNCERTAIN(Icons.Outlined.WarningAmber),
    FAILED(Icons.Outlined.ErrorOutline),
    CLEARED(Icons.Outlined.DeleteSweep),
    CANCELED(Icons.Outlined.Cancel),
    ENDED(Icons.Outlined.LinkOff),
    EMPTY(Icons.Outlined.SearchOff),
}

@Composable
internal fun ShareResult(
    title: StringResource,
    headline: StringResource,
    outcome: ShareOutcome = ShareOutcome.NEUTRAL,
) {
    val controller = LocalNavigationController.current
    WizardLayout {
        ShareStatusPage(
            title = title,
            step = outcome,
            bottomBar = {
                ShareActionBar(stringResource(Res.string.done), { controller.queue(NavigationIntent.Pop) })
            },
        ) { result ->
            ShareOutcomeStatus(title = headline, outcome = result)
        }
    }
}

@Composable
internal fun ShareOutcomeIcon(
    outcome: ShareOutcome,
    size: Dp,
) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (outcome) {
        ShareOutcome.RECEIVED -> colors.okContainer to colors.onOkContainer
        ShareOutcome.UNCERTAIN -> colors.warningContainer to colors.onWarningContainer
        ShareOutcome.FAILED -> colors.errorContainer to colors.onErrorContainer
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    ShapedIcon(icon = outcome.icon, containerColor = container, contentColor = content, size = size)
}
