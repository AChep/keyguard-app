package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.BarcodeImageFormat
import com.artemchep.keyguard.common.model.BarcodeImageRequest
import com.artemchep.keyguard.feature.barcodetype.BarcodeImage
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.qr_placeholder
import com.artemchep.keyguard.res.qr_wifi_description_text
import com.artemchep.keyguard.res.vault_view_reveal_wifi_qr_action
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

private val WifiQrSize = 200.dp

@Composable
fun VaultViewQrItem(
    modifier: Modifier = Modifier,
    item: VaultViewItem.Qr,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Reserve the localized caption's height so the fields stay put on reveal.
        val caption = if (item.content is VaultViewItem.Qr.Content.Concealed) {
            Modifier.alpha(0f).clearAndSetSemantics {}
        } else {
            Modifier
        }
        Text(
            modifier = caption.widthIn(max = 240.dp),
            text = stringResource(Res.string.qr_wifi_description_text),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Content),
            color = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
        )
        when (val content = item.content) {
            is VaultViewItem.Qr.Content.Concealed -> ConcealedQr(
                modifier = Modifier.width(WifiQrSize).heightIn(min = WifiQrSize),
                onReveal = content.onReveal,
            )

            is VaultViewItem.Qr.Content.Revealed -> {
                val request = remember(content.data) {
                    BarcodeImageRequest(format = BarcodeImageFormat.QR_CODE, data = content.data)
                }
                BarcodeImage(
                    modifier = Modifier.size(WifiQrSize).clip(MaterialTheme.shapes.extraLarge),
                    imageModel = { request },
                    sensitive = true,
                )
            }
        }
    }
}

@Composable
private fun ConcealedQr(
    modifier: Modifier,
    onReveal: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onReveal),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(Res.drawable.qr_placeholder),
            contentDescription = null,
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
            alpha = 0.52f,
            modifier = Modifier.matchParentSize(),
        )
        Surface(
            modifier = Modifier.padding(4.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            contentColor = MaterialTheme.colorScheme.primary,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Outlined.Visibility, contentDescription = null)
                Text(
                    text = stringResource(Res.string.vault_view_reveal_wifi_qr_action),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
                )
            }
        }
    }
}

@Preview
@Composable
private fun ConcealedWifiQrPreview() {
    WizardPreview {
        VaultViewQrItem(
            item = VaultViewItem.Qr(
                id = "qr",
                content = VaultViewItem.Qr.Content.Concealed {},
            ),
        )
    }
}
