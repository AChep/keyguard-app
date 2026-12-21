package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.feature.home.vault.component.AccountListItemTextIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.IconTitle
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.iconImageVector
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.toColor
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

@Composable
internal fun WebItemHeader(view: WebView) {
    IconTitle(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = Dimens.textHorizontalPadding, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
        icon = { WebItemAvatar(view.item) },
        title = view.title.ifBlank { stringResource(Res.string.empty_value) },
        text = view.item?.detail,
    )
}

@Composable
internal fun WebShareIntro(
    view: WebView,
    scanned: Boolean,
    scan: () -> Unit,
) {
    val steps = listOf(
        stringResource(
            if (scanned) Res.string.web_share_address_step_title else Res.string.web_share_scan_step_title,
        ) to stringResource(
            if (scanned) Res.string.scanqr_confirm_web_text else Res.string.web_share_scan_text,
            webReceiverAddress(),
        ),
        stringResource(Res.string.vault_share_verify_step_title) to stringResource(
            if (scanned) Res.string.web_share_scanned_verify_step_text else Res.string.web_share_verify_step_text,
        ),
        stringResource(Res.string.web_share_send_step_title) to stringResource(
            if (view.itemFirst) Res.string.web_share_selected_step_text else Res.string.web_share_send_step_text,
        ),
    )
    ShareIntro(
        title = Res.string.web_share_title,
        scanned = scanned,
        scan = scan,
        onBack = view.back,
        steps = steps,
        infoText = Res.string.web_share_encryption_text,
    ) {
        if (view.item != null) {
            WebItemHeader(view)
        } else {
            ShareHeader(
                title = stringResource(Res.string.web_share_scan_title),
                text = stringResource(Res.string.web_share_intro_text),
            )
        }
    }
}
