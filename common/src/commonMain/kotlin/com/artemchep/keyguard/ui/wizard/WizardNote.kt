package com.artemchep.keyguard.ui.wizard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.warning
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.StatusCard
import com.artemchep.keyguard.ui.icons.ShapedIconSize
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.onWarningContainer
import com.artemchep.keyguard.ui.theme.warningContainer
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** A side note of a step, as the export notes. */
@Composable
internal fun WizardNote(
    text: String,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = wizardStartAlignment(),
) {
    Text(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.textHorizontalPadding),
        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = textAlign,
    )
}

@Composable
internal fun WizardWarning(
    message: StringResource,
    vararg args: Any,
) {
    WizardWarning(stringResource(message, *args))
}

@Composable
internal fun WizardWarning(
    message: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    horizontalPadding: Dp = Dimens.textHorizontalPadding,
    supportingContent: (@Composable () -> Unit)? = null,
) {
    WizardMessage(
        message = message,
        modifier = modifier,
        detail = detail,
        horizontalPadding = horizontalPadding,
        supportingContent = supportingContent,
    ) { size ->
        WizardWarningIcon(size = size)
    }
}

/** Reveal the outcome of a check even when the user has scrolled to the end of the review. */
@Composable
internal fun Modifier.revealWizardMessage(text: String): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(text) {
        withFrameNanos { }
        requester.bringIntoView()
    }
    return bringIntoViewRequester(requester).semantics { liveRegion = LiveRegionMode.Polite }
}

@Composable
internal fun WizardError(text: String) {
    WizardMessage(
        message = text,
        modifier = Modifier.revealWizardMessage(text),
        style = MaterialTheme.typography.titleSmall.copy(color = MaterialTheme.colorScheme.error),
    ) { size ->
        WizardBadge(
            icon = Icons.Outlined.ErrorOutline,
            size = size,
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
internal fun WizardInfo(
    text: String,
    detail: String? = null,
    modifier: Modifier = Modifier,
) {
    WizardMessage(
        message = text,
        detail = detail,
        modifier = modifier,
        style = if (detail == null) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
    ) { size ->
        WizardBadge(
            icon = Icons.Outlined.Info,
            size = size,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Center the icon on the first line instead of the middle of a wrapped paragraph. */
@Composable
internal fun WizardMessage(
    message: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    horizontalPadding: Dp = Dimens.textHorizontalPadding,
    style: TextStyle = MaterialTheme.typography.titleSmall,
    supportingContent: (@Composable () -> Unit)? = null,
    icon: @Composable (Dp) -> Unit,
) {
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    val badgeSize = lineHeight.coerceIn(28.dp, 32.dp)
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = horizontalPadding)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.heightIn(min = lineHeight).wrapContentHeight()) {
            icon(badgeSize)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                message,
                modifier = Modifier.heightIn(min = badgeSize).wrapContentHeight(),
                style = style.copy(textDirection = TextDirection.Content),
                textAlign = wizardStartAlignment(),
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    textAlign = wizardStartAlignment(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            supportingContent?.invoke()
        }
    }
}

@Composable
internal fun WizardWarningIcon(size: Dp = 28.dp) {
    WizardBadge(
        icon = Icons.Outlined.WarningAmber,
        size = size,
        containerColor = MaterialTheme.colorScheme.warningContainer,
        contentColor = MaterialTheme.colorScheme.onWarningContainer,
        contentDescription = stringResource(Res.string.warning),
    )
}

/** The leading icon of a [WizardMessage]. */
@Composable
internal fun WizardBadge(
    icon: ImageVector,
    size: Dp,
    containerColor: Color,
    contentColor: Color,
    contentDescription: String? = null,
) {
    Avatar(modifier = Modifier.size(size), color = containerColor) {
        Icon(
            icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(size - 8.dp),
            tint = contentColor,
        )
    }
}

/** A step that waits: the loading indicator of the status cards. */
@Composable
internal fun WizardLoading(
    title: String,
    text: String? = null,
) {
    StatusCard(
        icon = {
            KeyguardLoadingIndicator(
                modifier = Modifier.size(ShapedIconSize),
                contained = true,
            )
        },
        title = title,
        text = text,
    )
}
