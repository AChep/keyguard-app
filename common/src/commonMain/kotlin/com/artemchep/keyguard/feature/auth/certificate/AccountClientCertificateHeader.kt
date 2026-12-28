package com.artemchep.keyguard.feature.auth.certificate

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.GppBad
import androidx.compose.material.icons.outlined.GppGood
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.home.vault.component.VaultViewOutlinedBadge
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.attachment_preview_pem_status_not_yet_valid_text
import com.artemchep.keyguard.res.client_certificate_add
import com.artemchep.keyguard.res.client_certificate_empty_text
import com.artemchep.keyguard.res.client_certificate_empty_title
import com.artemchep.keyguard.res.client_certificate_expired
import com.artemchep.keyguard.res.client_certificate_file_types
import com.artemchep.keyguard.res.client_certificate_issuer
import com.artemchep.keyguard.res.client_certificate_system_choose
import com.artemchep.keyguard.res.client_certificate_unsaved
import com.artemchep.keyguard.res.expiring_soon
import com.artemchep.keyguard.res.expires
import com.artemchep.keyguard.res.valid_from
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.ShapedIcon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.ok
import com.artemchep.keyguard.ui.theme.okContainer
import com.artemchep.keyguard.ui.theme.onOkContainer
import com.artemchep.keyguard.ui.theme.onWarningContainer
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.theme.warningContainer
import org.jetbrains.compose.resources.stringResource

private const val CLIENT_CERTIFICATE_TRACK_ALPHA = 0.24f

/**
 * The certificate at a glance: its health, who issued it and how
 * much of its validity period is left. Starts a segmented group.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ClientCertificateHeader(
    certificate: AccountClientCertificateState.Certificate,
    unsaved: Boolean,
    modifier: Modifier = Modifier,
) {
    val appearance = clientCertificateAppearance(certificate.status)
    val accent by animateColorAsState(
        targetValue = appearance.accent,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    FlatSurfaceExpressive(
        modifier = modifier,
        shapeState = ShapeState.START,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = Dimens.contentPadding,
                    vertical = 20.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ShapedIcon(
                    icon = appearance.icon,
                    containerColor = appearance.container,
                    contentColor = appearance.onContainer,
                )
                ClientCertificateTitle(
                    modifier = Modifier
                        .weight(1f),
                    certificate = certificate,
                    unsaved = unsaved,
                )
            }
            val warning = when (certificate.status) {
                ClientCertificateStatus.EXPIRED -> Res.string.client_certificate_expired
                ClientCertificateStatus.NOT_YET_VALID -> Res.string.attachment_preview_pem_status_not_yet_valid_text
                ClientCertificateStatus.EXPIRING_SOON -> Res.string.expiring_soon
                else -> null
            }
            if (warning != null) {
                Text(
                    text = stringResource(warning),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (certificate.progress != null) {
                ClientCertificateValidity(
                    progress = certificate.progress,
                    validFrom = certificate.validFrom,
                    expiresOn = certificate.expiresOn,
                    color = accent,
                )
            }
        }
    }
}

@Composable
private fun ClientCertificateTitle(
    certificate: AccountClientCertificateState.Certificate,
    unsaved: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
    ) {
        Text(
            text = certificate.displayName,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (certificate.issuerName != null) {
            Text(
                text = stringResource(Res.string.client_certificate_issuer, certificate.issuerName),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (unsaved) {
            Spacer(
                modifier = Modifier
                    .height(8.dp),
            )
            VaultViewOutlinedBadge(
                text = stringResource(Res.string.client_certificate_unsaved),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ClientCertificateValidity(
    progress: Float,
    validFrom: String?,
    expiresOn: String?,
    color: Color,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
    )
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LinearWavyProgressIndicator(
            // The two dates convey the validity period more precisely than a percentage.
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
            progress = { animatedProgress },
            color = color,
            trackColor = color.combineAlpha(CLIENT_CERTIFICATE_TRACK_ALPHA),
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val from = stringResource(Res.string.valid_from)
            val until = stringResource(Res.string.expires)
            if (maxWidth < 280.dp * LocalDensity.current.fontScale) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClientCertificateDate(from, validFrom, TextAlign.Start)
                    ClientCertificateDate(until, expiresOn, TextAlign.Start)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ClientCertificateDate(from, validFrom, TextAlign.Start, Modifier.weight(1f))
                    ClientCertificateDate(until, expiresOn, TextAlign.End, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ClientCertificateDate(
    label: String,
    value: String?,
    textAlign: TextAlign,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {},
    ) {
        Text(
            modifier = Modifier
                .fillMaxWidth(),
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
            textAlign = textAlign,
        )
        Text(
            modifier = Modifier
                .fillMaxWidth(),
            text = value.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = textAlign,
        )
    }
}

/** Shown instead of the header while no certificate is set. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ClientCertificateEmptyCard(
    onAdd: (() -> Unit)?,
    /** Offers the certificates of the system too. */
    systemStore: Boolean,
    onChooseSystem: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .padding(horizontal = Dimens.horizontalPadding)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.extraLarge,
            )
            .padding(
                horizontal = Dimens.horizontalPadding,
                vertical = 20.dp,
            ),
    ) {
        ShapedIcon(
            icon = Icons.Outlined.Shield,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        Spacer(
            modifier = Modifier
                .height(Dimens.verticalPadding),
        )
        Text(
            text = stringResource(Res.string.client_certificate_empty_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(
            modifier = Modifier
                .height(4.dp),
        )
        Text(
            text = stringResource(Res.string.client_certificate_empty_text),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
        )
        Spacer(
            modifier = Modifier
                .height(20.dp),
        )
        ClientCertificateAddButton(
            onClick = onAdd,
        )
        Spacer(
            modifier = Modifier
                .height(8.dp),
        )
        Text(
            modifier = Modifier
                .fillMaxWidth(),
            text = stringResource(Res.string.client_certificate_file_types),
            style = MaterialTheme.typography.bodySmall,
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
            textAlign = TextAlign.Center,
        )
        if (systemStore) ClientCertificateChooseSystemButton(onClick = onChooseSystem)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ClientCertificateChooseSystemButton(
    onClick: (() -> Unit)?,
) {
    OutlinedButton(
        modifier = Modifier
            .padding(top = 12.dp)
            .fillMaxWidth(),
        shapes = ButtonDefaults.shapes(),
        enabled = onClick != null,
        onClick = {
            onClick?.invoke()
        },
    ) {
        ClientCertificateButtonContent(
            icon = Icons.Outlined.PhonelinkLock,
            text = stringResource(Res.string.client_certificate_system_choose),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ClientCertificateAddButton(
    onClick: (() -> Unit)?,
) {
    Button(
        modifier = Modifier
            .fillMaxWidth(),
        shapes = ButtonDefaults.shapes(),
        enabled = onClick != null,
        onClick = {
            onClick?.invoke()
        },
    ) {
        ClientCertificateButtonContent(
            icon = Icons.Outlined.FileOpen,
            text = stringResource(Res.string.client_certificate_add),
        )
    }
}

@Composable
private fun ClientCertificateButtonContent(
    icon: ImageVector,
    text: String,
) {
    Icon(
        modifier = Modifier
            .size(ButtonDefaults.IconSize),
        imageVector = icon,
        contentDescription = null,
    )
    Spacer(
        modifier = Modifier
            .size(ButtonDefaults.IconSpacing),
    )
    Text(
        text = text,
    )
}

private data class ClientCertificateAppearance(
    val icon: ImageVector,
    val accent: Color,
    val container: Color,
    val onContainer: Color,
)

@Composable
private fun clientCertificateAppearance(
    status: ClientCertificateStatus?,
): ClientCertificateAppearance = when (status) {
    ClientCertificateStatus.VALID -> ClientCertificateAppearance(
        icon = Icons.Outlined.GppGood,
        accent = MaterialTheme.colorScheme.ok,
        container = MaterialTheme.colorScheme.okContainer,
        onContainer = MaterialTheme.colorScheme.onOkContainer,
    )

    ClientCertificateStatus.EXPIRING_SOON -> ClientCertificateAppearance(
        icon = Icons.Outlined.GppMaybe,
        accent = MaterialTheme.colorScheme.warning,
        container = MaterialTheme.colorScheme.warningContainer,
        onContainer = MaterialTheme.colorScheme.onWarningContainer,
    )

    ClientCertificateStatus.EXPIRED,
    ClientCertificateStatus.NOT_YET_VALID,
    null,
    -> ClientCertificateAppearance(
        icon = Icons.Outlined.GppBad,
        accent = MaterialTheme.colorScheme.error,
        container = MaterialTheme.colorScheme.errorContainer,
        onContainer = MaterialTheme.colorScheme.onErrorContainer,
    )
}
