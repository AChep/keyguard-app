package com.artemchep.keyguard.feature.qr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Web
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.component.surfaceColorAtElevationSemi
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.grid.GridCardContent
import com.artemchep.keyguard.ui.grid.GridCardSpacing
import com.artemchep.keyguard.ui.icons.KeyguardPasskey
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private const val LANDSCAPE_GUIDE_WEIGHT = 1.2f

/** Keep the live preview visible while the guide scrolls, including in landscape. */
@Composable
fun VaultQrLayout(
    capabilities: VaultQrCapabilities,
    canLoadImage: Boolean,
    camera: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 600.dp && maxWidth > maxHeight) {
            val cameraWidth = maxHeight
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = cameraWidth)) {
                        camera()
                    }
                }
                VaultQrGuide(capabilities, canLoadImage, Modifier.weight(LANDSCAPE_GUIDE_WEIGHT))
            }
        } else {
            val cameraWidth = minOf(maxWidth, maxHeight * 0.52f, 420.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.widthIn(max = cameraWidth).heightIn(max = cameraWidth).verticalScroll(
                        rememberScrollState(),
                    ),
                ) {
                    Box(Modifier.widthIn(max = cameraWidth)) {
                        camera()
                    }
                }
                VaultQrGuide(capabilities, canLoadImage, Modifier.widthIn(max = 600.dp))
            }
        }
    }
}

private class ScanCard(
    val icon: ImageVector,
    val title: StringResource,
    val detail: StringResource,
)

private fun VaultQrAction.card() = when (this) {
    VaultQrAction.PASSKEY -> ScanCard(
        Icons.Outlined.KeyguardPasskey,
        Res.string.passkeys,
        Res.string.scanqr_passkey_text,
    )

    VaultQrAction.BROWSER -> ScanCard(Icons.Outlined.Web, Res.string.phone_share_title, Res.string.scanqr_browser_text)

    VaultQrAction.WEB -> ScanCard(
        Icons.AutoMirrored.Outlined.Send,
        Res.string.web_share_title,
        Res.string.scanqr_web_text,
    )

    VaultQrAction.PAIR -> ScanCard(
        Icons.Outlined.Devices,
        Res.string.app_link_link_device_title,
        Res.string.scanqr_link_text,
    )

    VaultQrAction.AUTHENTICATOR -> ScanCard(
        Icons.Outlined.Timer,
        Res.string.scanqr_authenticator_title,
        Res.string.scanqr_authenticator_text,
    )

    VaultQrAction.MIGRATION -> ScanCard(
        Icons.Outlined.FileDownload,
        Res.string.import_source_google_authenticator_title,
        Res.string.scanqr_migration_text,
    )

    VaultQrAction.UNSUPPORTED -> error("Unsupported QR action")
}

@Composable
private fun VaultQrGuide(
    capabilities: VaultQrCapabilities,
    canLoadImage: Boolean,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = Dimens.horizontalPadding)) {
        val minWidth = 160.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = if (maxWidth >= minWidth * 2 + GridCardSpacing) 2 else 1
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(GridCardSpacing),
        ) {
            Text(
                modifier = Modifier.semantics { heading() }.padding(bottom = 4.dp),
                text = stringResource(Res.string.scanqr_supported_title),
                style = MaterialTheme.typography.titleMedium,
            )
            capabilities.actions.chunked(columns).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(GridCardSpacing),
                ) {
                    row.forEach { action ->
                        VaultQrCard(action.card(), Modifier.weight(1f).fillMaxHeight())
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
            if (canLoadImage) {
                Text(
                    text = stringResource(Res.string.scanqr_file_support_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VaultQrCard(
    card: ScanCard,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceColorAtElevationSemi(1.dp),
    ) {
        GridCardContent(leading = { Icon(card.icon, null, tint = MaterialTheme.colorScheme.primary) }) {
            Text(stringResource(card.title), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(card.detail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
