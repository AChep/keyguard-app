package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.feature.home.vault.component.AccountListItemTextIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.iconImageVector
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.toColor
import com.artemchep.keyguard.ui.wizard.WizardHeading
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun WebItemAvatar(
    row: WebRow?,
    picker: Boolean = false,
) {
    val avatar = row?.avatar
    if (avatar == null) {
        Avatar { Icon(row?.type?.iconImageVector() ?: Icons.Outlined.KeyguardCipher, null) }
        return
    }
    // Only the initials live inside a fixed-size badge. Keep the full item title scalable.
    val density = LocalDensity.current
    val badgeDensity = Density(density.density, density.fontScale.coerceAtMost(1.2f))
    CompositionLocalProvider(LocalDensity provides badgeDensity) {
        AccountListItemTextIcon(
            icon = avatar.icon,
            accentLight = avatar.accentLight.toColor(),
            accentDark = avatar.accentDark.toColor(),
            active = avatar.active,
            favorite = false,
            reprompt = picker && avatar.reprompt,
            attachments = false,
        )
    }
}

@Composable
internal fun WebItemHeader(view: WebView) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = Dimens.textHorizontalPadding, vertical = 4.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (view.stage == WebStage.UNLOCK) {
            Avatar { Icon(Icons.Outlined.Lock, null) }
        } else {
            WebItemAvatar(view.item)
        }
        Column {
            Text(
                view.title.ifBlank { stringResource(Res.string.empty_value) },
                style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
            )
            view.item?.detail?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun WebShareIntro(
    view: WebView,
    scanned: Boolean,
    scan: () -> Unit,
) {
    val steps = listOf(
        ShareStep(
            Icons.Outlined.QrCode,
            stringResource(
                if (scanned) Res.string.item_share_check_device_step_title else Res.string.item_share_scan_step_title,
            ),
            if (scanned) {
                stringResource(Res.string.scanqr_confirm_item_share_text, webReceiverAddress())
            } else {
                stringResource(
                    Res.string.item_share_scan_text,
                    stringResource(Res.string.home_vault_label),
                    stringResource(Res.string.more),
                    stringResource(Res.string.item_receive_action),
                    webReceiverAddress(),
                )
            },
        ),
        ShareStep(
            Icons.Outlined.VerifiedUser,
            stringResource(Res.string.vault_share_verify_step_title),
            stringResource(
                if (scanned) Res.string.item_share_scanned_verify_step_text else Res.string.item_share_verify_step_text,
            ),
        ),
        ShareStep(
            Icons.AutoMirrored.Outlined.Send,
            stringResource(Res.string.web_share_send_step_title),
            stringResource(
                if (view.itemFirst) Res.string.web_share_selected_step_text else Res.string.web_share_send_step_text,
                stringResource(Res.string.web_share_send_button),
            ),
        ),
    )
    ShareIntro(
        title = Res.string.item_share_title,
        scanned = scanned,
        scan = scan,
        onBack = view.back,
        steps = steps,
        infoText = Res.string.item_share_encryption_text,
        warning = Res.string.item_share_scan_warning,
    ) {
        WizardHeading(
            title = stringResource(Res.string.item_share_scan_title),
            text = if (view.item == null) stringResource(Res.string.item_share_description) else null,
        )
        if (view.item != null) WebItemHeader(view)
    }
}
