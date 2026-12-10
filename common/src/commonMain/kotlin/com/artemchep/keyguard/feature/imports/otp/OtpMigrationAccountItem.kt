package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.VaultViewTotpBadge2
import com.artemchep.keyguard.feature.home.vault.component.rememberSecretAccentColor
import com.artemchep.keyguard.feature.transfer.TransferBadge
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AvatarBuilder
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.warning
import org.jetbrains.compose.resources.stringResource

/**
 * One scanned account. Like a row of the import review, the check box
 * says whether it is imported; selecting the row chooses where it goes.
 */
@Composable
internal fun OtpMigrationAccountItem(
    item: OtpMigrationImportState.Item,
    copyText: CopyText?,
    enabled: Boolean,
    shapeState: Int,
) {
    val onIncludedChange by rememberUpdatedState(item.onIncludedChange)
    FlatDropdownSimpleExpressive(
        shapeState = shapeState,
        leading = {
            val accent = rememberSecretAccentColor(
                accentLight = item.accent.light,
                accentDark = item.accent.dark,
            )
            AvatarBuilder(
                icon = item.icon,
                accent = accent,
                active = item.included,
                badge = {
                    // Do nothing.
                },
            )
        },
        content = {
            FlatItemTextContent(
                title = {
                    Text(
                        text = item.title,
                    )
                },
                text = item.text?.let { text ->
                    // composable
                    {
                        Text(
                            text = text,
                        )
                    }
                },
            )
            OtpMigrationAccountDetails(
                item = item,
                copyText = copyText,
            )
        },
        dropdown = item.actions,
        trailing = {
            Checkbox(
                checked = item.included,
                enabled = enabled,
                onCheckedChange = { value ->
                    onIncludedChange(value)
                },
            )
        },
        enabled = enabled,
    )
}

@Composable
private fun OtpMigrationAccountDetails(
    item: OtpMigrationImportState.Item,
    copyText: CopyText?,
) {
    val totpToken = item.totpToken
    if (copyText != null) {
        VaultViewTotpBadge2(
            modifier = Modifier
                .padding(top = 8.dp),
            copyText = copyText,
            totpToken = totpToken,
        )
    }
    when (val target = item.target) {
        OtpMigrationImportState.Target.New -> TransferBadge(
            modifier = Modifier
                .padding(top = 8.dp),
            icon = Icons.Outlined.Add,
            label = stringResource(Res.string.otp_migration_target_new),
        )

        is OtpMigrationImportState.Target.Existing -> TransferBadge(
            modifier = Modifier
                .padding(top = 8.dp),
            icon = Icons.Outlined.Link,
            label = stringResource(Res.string.otp_migration_target_existing, target.name),
        )
    }
    if (item.inVault != null) {
        OtpMigrationAccountNote(
            icon = Icons.Outlined.Info,
            text = stringResource(Res.string.otp_migration_in_vault, item.inVault),
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
        )
    }
    if (item.replaces) {
        OtpMigrationAccountNote(
            icon = Icons.Outlined.Warning,
            text = stringResource(Res.string.otp_migration_target_replaces),
            color = MaterialTheme.colorScheme.warning,
        )
    }
}

@Composable
private fun OtpMigrationAccountNote(
    icon: ImageVector,
    text: String,
    color: Color,
) {
    Row(
        modifier = Modifier
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            modifier = Modifier
                .size(16.dp),
            imageVector = icon,
            contentDescription = null,
            tint = color,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
    }
}
