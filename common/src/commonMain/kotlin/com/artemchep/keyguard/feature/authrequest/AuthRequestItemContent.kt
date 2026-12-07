package com.artemchep.keyguard.feature.authrequest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemTextContent2
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.VaultViewLabelItem
import com.artemchep.keyguard.feature.home.vault.component.VaultViewTableItem
import com.artemchep.keyguard.feature.home.vault.component.VaultViewValueItem
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.colorizePassword
import com.artemchep.keyguard.ui.rememberCountdownText
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.time.rememberLocalizedRelativeTime

@Composable
fun AuthRequestItemContent(
    modifier: Modifier = Modifier,
    item: AuthRequestItem,
) = when (item) {
    is AuthRequestItem.Request -> AuthRequestRequestItem(modifier, item)
    is AuthRequestItem.Field -> AuthRequestFieldItem(modifier, item)
    is AuthRequestItem.Table -> VaultViewTableItem(modifier, item.table)
    is AuthRequestItem.Fingerprint -> VaultViewValueItem(modifier, item.value)
    is AuthRequestItem.Section -> Section(modifier, expressive = true)
    is AuthRequestItem.Note -> AuthRequestNoteItem(modifier, item)
    is AuthRequestItem.Hint -> AuthRequestHintItem(modifier, item)
    is AuthRequestItem.Actions -> AuthRequestActionsItem(modifier, item)
}

@Composable
private fun secondaryTextColor() = LocalContentColor.current
    .combineAlpha(MediumEmphasisAlpha)

@Composable
private fun AuthRequestRequestItem(
    modifier: Modifier,
    item: AuthRequestItem.Request,
) {
    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        leading = {
            Icon(item.deviceKind.icon(), null)
        },
        content = {
            FlatItemTextContent(
                title = {
                    Text(item.device)
                },
                text = {
                    Column {
                        // Colored as the phrase of the account screen.
                        val contentColor = LocalContentColor.current
                        val fingerprint = remember(item.fingerprint, contentColor) {
                            colorizePassword(
                                password = item.fingerprint,
                                contentColor = contentColor,
                            )
                        }
                        Text(
                            text = fingerprint,
                            fontFamily = monoFontFamily,
                        )
                        val time = rememberLocalizedRelativeTime(item.creationDate)
                        Text(
                            text = listOfNotNull(item.ipAddress, time)
                                .joinToString(separator = " · "),
                        )
                    }
                },
            )
        },
        onClick = item.onClick,
    )
}

/** Shown as enabled: it has nothing to click, but is not disabled either. */
@Composable
private fun AuthRequestFieldItem(
    modifier: Modifier,
    item: AuthRequestItem.Field,
) {
    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        leading = {
            Icon(item.icon, null)
        },
        content = {
            FlatItemTextContent2(
                title = {
                    Text(item.title)
                },
                text = {
                    Text(item.value)
                },
            )
            if (item.text != null) {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryTextColor(),
                )
            }
        },
        enabled = true,
    )
}

@Composable
private fun AuthRequestNoteItem(
    modifier: Modifier,
    item: AuthRequestItem.Note,
) {
    FlatSimpleNote(
        modifier = modifier,
        type = item.type,
        text = item.text,
    )
}

@Composable
private fun AuthRequestHintItem(
    modifier: Modifier,
    item: AuthRequestItem.Hint,
) {
    VaultViewLabelItem(
        modifier = modifier,
        item = VaultViewItem.Label(
            id = item.id,
            horizontalArrangement = Arrangement.Start,
            text = AnnotatedString(item.text),
        ),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AuthRequestActionsItem(
    modifier: Modifier,
    item: AuthRequestItem.Actions,
) {
    val enabled = !item.denying && !item.confirming
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.buttonHorizontalPadding,
                vertical = 8.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            modifier = Modifier
                .fillMaxWidth(),
            shapes = ButtonDefaults.shapes(),
            enabled = enabled,
            onClick = item.onDeny,
        ) {
            if (item.denying) {
                ButtonLoadingIndicator()
            }
            Text(item.denyText)
        }
        Button(
            modifier = Modifier
                .fillMaxWidth(),
            shapes = ButtonDefaults.shapes(),
            enabled = enabled,
            onClick = item.onConfirm,
        ) {
            if (item.confirming) {
                ButtonLoadingIndicator()
            }
            Text(item.confirmText)
            val countdown = rememberCountdownText(item.expirationDate)
            if (countdown != null) {
                Spacer(
                    modifier = Modifier
                        .width(4.dp),
                )
                Text(
                    text = "($countdown)",
                    color = LocalContentColor.current
                        .combineAlpha(MediumEmphasisAlpha),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun RowScope.ButtonLoadingIndicator() {
    KeyguardLoadingIndicator(
        modifier = Modifier
            .size(ButtonDefaults.IconSize),
    )
    Spacer(
        modifier = Modifier
            .width(ButtonDefaults.IconSpacing),
    )
}
