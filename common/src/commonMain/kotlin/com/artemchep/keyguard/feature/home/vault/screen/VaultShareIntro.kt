package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.InfoNote
import com.artemchep.keyguard.ui.InfoParagraph
import com.artemchep.keyguard.ui.NumberedStep
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardScaffold
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ShareIntro(
    title: StringResource,
    scanned: Boolean,
    scan: () -> Unit,
    steps: List<Pair<String, String>>,
    infoText: StringResource,
    warning: StringResource? = null,
    onBack: (() -> Unit)? = null,
    header: @Composable () -> Unit,
) {
    WizardScaffold(
        title = stringResource(title),
        step = title,
        navigationIcon = { WizardBackButton(onBack) },
        bottomBar = {
            ShareActionBar(stringResource(if (scanned) Res.string.continue_ else Res.string.scanqr_title), scan) {
                if (warning != null) ShareBarWarning(stringResource(warning))
            }
        },
    ) {
        header()
        Column {
            steps.forEachIndexed { index, (label, text) ->
                Box(Modifier.semantics(mergeDescendants = true) {}) {
                    NumberedStep(number = index + 1, title = label, text = text)
                }
            }
        }
        InfoNote { InfoParagraph(stringResource(Res.string.vault_share_encryption_title), stringResource(infoText)) }
    }
}

@Composable
internal fun ShareBarWarning(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.warning)
        InfoParagraph(text)
    }
}
