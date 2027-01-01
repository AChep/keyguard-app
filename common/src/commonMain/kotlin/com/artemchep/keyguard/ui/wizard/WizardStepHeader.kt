package com.artemchep.keyguard.ui.wizard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.platform.leIme
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.pref_item_automatic_backups_wizard_step_label
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.verticalPaddingHalf
import org.jetbrains.compose.resources.stringResource

internal val LocalCompactWizard = staticCompositionLocalOf { false }

internal data class WizardStepHeader(
    val stepNumber: Int,
    val stepCount: Int,
    val title: String,
    val detail: String?,
    val detailBelowInCompact: Boolean = false,
)

/** Use the active step as the toolbar title when a second heading would crowd out the form. */
@Composable
internal fun <T : Any> WizardStepScaffold(
    title: String,
    step: T?,
    header: @Composable (T) -> WizardStepHeader?,
    navigationIcon: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    content: @Composable (T) -> Unit,
) {
    WizardLayout { compact ->
        val current = step?.let { header(it) }
        WizardScaffold(
            title = if (compact) current?.title ?: title else title,
            step = step,
            navigationIcon = navigationIcon,
            bottomBar = bottomBar,
        ) { page ->
            // The previous step remains composed while it fades out.
            val info = if (page == step) current else header(page)
            val below = compact && info?.detailBelowInCompact == true
            if (info != null) {
                WizardHeader(
                    stepNumber = info.stepNumber,
                    stepCount = info.stepCount,
                    title = info.title.takeUnless { compact },
                    detail = info.detail.takeUnless { below },
                )
            }
            content(page)
            if (below) info.detail?.let { WizardNote(it) }
        }
    }
}

@Composable
fun WizardHeader(
    stepNumber: Int,
    stepCount: Int,
    title: String?,
    detail: String?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.verticalPadding)) {
        Column(
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(Dimens.verticalPaddingHalf),
        ) {
            WizardProgress(stepNumber, stepCount)
        }
        if (title != null || detail != null) {
            WizardHeading(title, detail)
        }
    }
}

/** Measure the space left for the step and its actions, including when the keyboard is open. */
@Composable
internal fun WizardLayout(content: @Composable BoxWithConstraintsScope.(compact: Boolean) -> Unit) {
    // Measure the usable height before deciding which notes can stay pinned.
    BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.leIme)) {
        val compact = maxHeight < 480.dp * LocalDensity.current.fontScale
        CompositionLocalProvider(LocalCompactWizard provides compact) {
            content(compact)
        }
    }
}

@Composable
internal fun WizardProgress(
    stepNumber: Int,
    stepCount: Int,
    trailing: (@Composable () -> Unit)? = null,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            // The label is shared by every wizard, the key
            // keeps its name to keep the translations.
            text = stringResource(
                Res.string.pref_item_automatic_backups_wizard_step_label,
                stepNumber,
                stepCount,
            ),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        trailing?.invoke()
    }
    LinearProgressIndicator(
        modifier = Modifier.fillMaxWidth(),
        progress = { stepNumber.toFloat() / stepCount },
    )
}

@Composable
internal fun WizardCompactHeading(
    title: String,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        title,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(vertical = 4.dp).semantics {
            heading()
            liveRegion = LiveRegionMode.Polite
        },
        style = wizardHeadingStyle(compact = true),
    )
}

@Composable
internal fun wizardHeadingStyle(compact: Boolean = false) = if (compact) {
    MaterialTheme.typography.titleMedium
} else {
    MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Medium)
}

@Composable
internal fun WizardHeading(
    title: String?,
    text: String?,
    centered: Boolean = false,
) {
    val align = if (centered) TextAlign.Center else wizardStartAlignment()
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.textHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (title != null) {
            Text(
                text = title,
                modifier = Modifier.fillMaxWidth().semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
                style = wizardHeadingStyle(),
                textAlign = align,
            )
        }
        if (text != null) {
            Text(
                text = text,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = align,
            )
        }
    }
}

/** Text direction follows what is written, while a wrapped paragraph stays aligned with its leading icon. */
@Composable
internal fun wizardStartAlignment() = when (LocalLayoutDirection.current) {
    LayoutDirection.Ltr -> TextAlign.Left
    LayoutDirection.Rtl -> TextAlign.Right
}
