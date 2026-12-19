package com.artemchep.keyguard.feature.imports

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AppShortcut
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.home.settings.backups.icon
import com.artemchep.keyguard.feature.home.settings.backups.titleRes
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.platform.LocalLeContext
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.grid.GridCard
import com.artemchep.keyguard.ui.grid.GridCardContent
import com.artemchep.keyguard.ui.grid.GridCardMinCellWidth
import com.artemchep.keyguard.ui.grid.GridCardSpacing
import com.artemchep.keyguard.ui.grid.SimpleGridLayout
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.isDark
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The idle step of the import flow: where the items can come from.
 */
internal fun LazyListScope.importStartContent(
    stage: ImportState.Stage.Start,
) {
    item("start.header") {
        Text(
            modifier = Modifier
                .padding(
                    horizontal = Dimens.textHorizontalPadding,
                    vertical = 8.dp,
                ),
            text = stringResource(Res.string.import_header_text),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
    importDeviceContent(
        onCredentialExchange = stage.onCredentialExchange,
    )
    importAuthenticatorContent(
        onGoogleAuthenticator = stage.onGoogleAuthenticator,
    )
    if (stage.formats.isNotEmpty()) {
        item("start.file.section") {
            Section(
                text = stringResource(Res.string.import_source_file_section),
                expressive = true,
            )
        }
        item("start.file.formats") {
            ImportFormatGrid(
                formats = stage.formats,
            )
        }
    }
    importBackupLocationsContent(
        locations = stage.backupLocations,
    )
    stage.onLearnMore?.let { onLearnMore ->
        item("start.learn_more") {
            Column {
                ImportLearnMoreButton(
                    onClick = onLearnMore,
                )
            }
        }
    }
}

private fun LazyListScope.importDeviceContent(
    onCredentialExchange: ((LeContext) -> Unit)?,
) {
    if (onCredentialExchange == null) {
        return
    }
    item("start.device.section") {
        Section(
            text = stringResource(Res.string.import_source_device_section),
            expressive = true,
        )
    }
    item("start.device.credential_exchange") {
        ImportCredentialExchangeItem(
            onClick = onCredentialExchange,
        )
    }
}

private fun LazyListScope.importAuthenticatorContent(
    onGoogleAuthenticator: () -> Unit,
) {
    item("start.authenticator.section") {
        Section(
            text = stringResource(Res.string.import_source_authenticator_section),
            expressive = true,
        )
    }
    item("start.authenticator.google") {
        ImportGoogleAuthenticatorItem(
            onClick = onGoogleAuthenticator,
        )
    }
}

private fun LazyListScope.importBackupLocationsContent(
    locations: List<ImportState.Stage.Start.BackupLocation>,
) {
    if (locations.isEmpty()) {
        return
    }
    item("start.backup.section") {
        Section(
            text = stringResource(Res.string.import_source_backup_section),
            expressive = true,
        )
    }
    itemsIndexed(
        items = locations,
        key = { _, location -> "start.backup.${location.kind.name}" },
    ) { index, location ->
        val shapeState = getShapeState(
            list = locations,
            index = index,
            predicate = { _, _ -> true },
        )
        ImportBackupLocationItem(
            location = location,
            shapeState = shapeState,
        )
    }
}

@Composable
private fun ImportCredentialExchangeItem(
    onClick: (LeContext) -> Unit,
) {
    val context by rememberUpdatedState(LocalLeContext)
    val updatedOnClick by rememberUpdatedState(onClick)
    FlatItemSimpleExpressive(
        leading = {
            Icon(Icons.Outlined.AppShortcut, null)
        },
        title = {
            Text(
                text = stringResource(Res.string.import_source_credential_exchange_title),
            )
        },
        text = {
            Text(
                text = stringResource(Res.string.credential_exchange_import_header_text),
            )
        },
        trailing = {
            ChevronIcon()
        },
        onClick = {
            updatedOnClick(context)
        },
    )
}

@Composable
private fun ImportGoogleAuthenticatorItem(
    onClick: () -> Unit,
) {
    FlatItemSimpleExpressive(
        leading = {
            Icon(Icons.Outlined.QrCodeScanner, null)
        },
        title = {
            Text(
                text = stringResource(Res.string.import_source_google_authenticator_title),
            )
        },
        text = {
            Text(
                text = stringResource(Res.string.import_source_google_authenticator_text),
            )
        },
        trailing = {
            ChevronIcon()
        },
        onClick = onClick,
    )
}

/**
 * The file formats as a grid of cards, like the GPG tools.
 */
@Composable
private fun ImportFormatGrid(
    formats: List<ImportState.Stage.Start.Format>,
) {
    SimpleGridLayout(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.contentPadding),
        mainAxisSpacing = GridCardSpacing,
        crossAxisSpacing = GridCardSpacing,
        minCellWidth = GridCardMinCellWidth,
    ) {
        formats.forEach { format ->
            ImportFormatCard(
                format = format,
            )
        }
    }
}

@Composable
private fun ImportFormatCard(
    format: ImportState.Stage.Start.Format,
) {
    GridCard(
        modifier = Modifier
            .fillMaxWidth(),
        onClick = format.onClick,
    ) {
        GridCardContent(
            leading = {
                ImportFormatIconContent(
                    icon = format.icon,
                )
            },
        ) {
            Text(
                text = format.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (format.text != null) {
                Text(
                    text = format.text,
                    color = LocalContentColor.current
                        .combineAlpha(MediumEmphasisAlpha),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ImportFormatIconContent(
    icon: ImportFormatIcon,
) = when (icon) {
    is ImportFormatIcon.Logo -> {
        val res = if (MaterialTheme.colorScheme.isDark) {
            icon.darkRes
        } else {
            icon.res
        }
        // A logo fills the avatar, with no tint behind its corners.
        Avatar(
            color = Color.Transparent,
        ) {
            Image(
                modifier = Modifier
                    .fillMaxSize(),
                painter = painterResource(res),
                contentDescription = null,
            )
        }
    }

    is ImportFormatIcon.Vector -> {
        Avatar {
            Icon(
                imageVector = icon.imageVector,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun ImportBackupLocationItem(
    location: ImportState.Stage.Start.BackupLocation,
    shapeState: Int,
) {
    FlatItemSimpleExpressive(
        shapeState = shapeState,
        leading = {
            Icon(location.kind.icon, null)
        },
        title = {
            Text(
                text = stringResource(location.kind.titleRes),
            )
        },
        trailing = {
            ChevronIcon()
        },
        onClick = location.onClick,
    )
}

@Composable
private fun ColumnScope.ImportLearnMoreButton(
    onClick: () -> Unit,
) {
    val updatedOnClick by rememberUpdatedState(onClick)
    Spacer(
        modifier = Modifier
            .height(16.dp),
    )
    TextButton(
        modifier = Modifier
            .padding(
                horizontal = Dimens.buttonHorizontalPadding,
            ),
        onClick = updatedOnClick,
    ) {
        Icon(
            modifier = Modifier
                .size(18.dp),
            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = null,
        )
        Spacer(
            modifier = Modifier
                .width(Dimens.buttonIconPadding),
        )
        Text(
            text = stringResource(Res.string.import_learn_more),
        )
    }
}
