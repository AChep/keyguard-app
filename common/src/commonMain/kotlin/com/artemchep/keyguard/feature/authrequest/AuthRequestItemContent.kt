package com.artemchep.keyguard.feature.authrequest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemTextContent2
import com.artemchep.keyguard.feature.home.vault.component.VaultViewLabelItem
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.isDark

/** The colors of the fingerprint phrase in the Bitwarden apps. */
private val FingerprintColorDark = Color(0xFFFF8FD0)
private val FingerprintColorLight = Color(0xFFC01176)

@Composable
fun AuthRequestItemContent(
    modifier: Modifier = Modifier,
    item: AuthRequestItem,
) = when (item) {
    is AuthRequestItem.Account -> AuthRequestAccountItem(modifier, item)
    is AuthRequestItem.Request -> AuthRequestRequestItem(modifier, item)
    is AuthRequestItem.Header -> AuthRequestHeaderItem(modifier, item)
    is AuthRequestItem.Field -> AuthRequestFieldItem(modifier, item)
    is AuthRequestItem.Note -> AuthRequestNoteItem(modifier, item)
    is AuthRequestItem.Actions -> AuthRequestActionsItem(modifier, item)
}

@Composable
private fun fingerprintColor(): Color {
    if (MaterialTheme.colorScheme.isDark) {
        return FingerprintColorDark
    }
    return FingerprintColorLight
}

@Composable
private fun secondaryTextColor() = LocalContentColor.current
    .combineAlpha(MediumEmphasisAlpha)

@Composable
private fun AuthRequestAccountItem(
    modifier: Modifier,
    item: AuthRequestItem.Account,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.textHorizontalPadding,
                vertical = 16.dp,
            ),
    ) {
        Text(
            text = item.email,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = item.server,
            style = MaterialTheme.typography.bodyMedium,
            color = secondaryTextColor(),
        )
    }
}

@Composable
private fun AuthRequestRequestItem(
    modifier: Modifier,
    item: AuthRequestItem.Request,
) {
    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        content = {
            FlatItemTextContent2(
                title = {
                    Text(item.fingerprintTitle)
                },
                text = {
                    Text(
                        text = item.fingerprint,
                        color = fingerprintColor(),
                    )
                },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            ) {
                Text(
                    modifier = Modifier
                        .weight(1f),
                    text = item.deviceType,
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryTextColor(),
                )
                Text(
                    text = item.date,
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryTextColor(),
                )
            }
        },
        onClick = item.onClick,
    )
}

@Composable
private fun AuthRequestHeaderItem(
    modifier: Modifier,
    item: AuthRequestItem.Header,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.textHorizontalPadding,
                vertical = 8.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleLarge,
        )
        if (item.text != null) {
            Text(
                text = item.text,
                style = MaterialTheme.typography.bodyMedium,
                color = secondaryTextColor(),
            )
        }
    }
}

/** Shown as enabled: it has nothing to click, but is not disabled either. */
@Composable
private fun AuthRequestFieldItem(
    modifier: Modifier,
    item: AuthRequestItem.Field,
) {
    val valueColor = if (item.fingerprint) fingerprintColor() else Color.Unspecified
    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        content = {
            FlatItemTextContent2(
                title = {
                    Text(item.title)
                },
                text = {
                    Text(
                        text = item.value,
                        color = valueColor,
                    )
                },
            )
        },
        enabled = true,
    )
}

@Composable
private fun AuthRequestNoteItem(
    modifier: Modifier,
    item: AuthRequestItem.Note,
) {
    VaultViewLabelItem(
        modifier = modifier,
        item = VaultViewItem.Label(
            id = item.id,
            horizontalArrangement = Arrangement.Start,
            text = AnnotatedString(item.text),
            error = true,
        ),
    )
}

@Composable
private fun AuthRequestActionsItem(
    modifier: Modifier,
    item: AuthRequestItem.Actions,
) {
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
            onClick = item.onDeny,
        ) {
            Text(item.denyText)
        }
        Button(
            modifier = Modifier
                .fillMaxWidth(),
            onClick = item.onConfirm,
        ) {
            Text(item.confirmText)
        }
    }
}
