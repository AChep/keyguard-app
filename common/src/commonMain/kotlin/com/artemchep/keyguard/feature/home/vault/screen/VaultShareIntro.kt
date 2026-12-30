package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardBadge
import com.artemchep.keyguard.ui.wizard.WizardLayout
import com.artemchep.keyguard.ui.wizard.WizardMessage
import com.artemchep.keyguard.ui.wizard.WizardScaffold
import com.artemchep.keyguard.ui.wizard.WizardWarning
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ShareIntro(
    title: StringResource,
    scanned: Boolean,
    scan: () -> Unit,
    steps: List<ShareStep>,
    infoText: StringResource,
    warning: StringResource? = null,
    onBack: (() -> Unit)? = null,
    header: @Composable () -> Unit,
) {
    WizardLayout { compact ->
        WizardScaffold(
            title = stringResource(title),
            step = title,
            navigationIcon = { WizardBackButton(onBack) },
            bottomBar = {
                ShareActionBar(
                    text = stringResource(if (scanned) Res.string.continue_ else Res.string.scanqr_title),
                    onClick = scan,
                    icon = if (scanned) null else Icons.Outlined.QrCodeScanner,
                ) {
                    if (warning != null && !compact) ShareBarWarning(stringResource(warning))
                }
            },
        ) {
            header()
            if (warning != null && compact) WizardWarning(warning)
            steps.forEach { step ->
                ShareGuidance(step.icon, step.title, step.detail)
            }
            ShareGuidance(
                Icons.Outlined.Lock,
                stringResource(Res.string.vault_share_encryption_title),
                stringResource(infoText),
                subtle = true,
            )
        }
    }
}

/** A guide row, with an icon for the task instead of a second set of wizard step numbers. */
@Composable
internal fun ShareGuidance(
    icon: ImageVector,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    subtle: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    WizardMessage(
        message = title,
        modifier = modifier,
        detail = detail,
        style = MaterialTheme.typography.titleMedium,
    ) { size ->
        WizardBadge(
            icon = icon,
            size = size,
            containerColor = if (subtle) colors.surfaceContainer else colors.primaryContainer,
            contentColor = if (subtle) colors.onSurfaceVariant else colors.onPrimaryContainer,
        )
    }
}

@Composable
internal fun ShareBarWarning(text: String) {
    WizardWarning(
        message = text,
        modifier = Modifier.padding(bottom = 8.dp),
        horizontalPadding = Dimens.buttonHorizontalPadding,
    )
}
